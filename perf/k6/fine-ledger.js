// 벌금 조회 API 부하 테스트 (#88). perf/k6/run.sh 가 환경 변수를 넘겨 실행한다.
//
// 한 번의 반복(iteration) = 한 사용자가 벌금 화면을 여는 흐름:
//   요약 → 원장 첫 페이지 → 그 페이지의 nextCursor 로 다음 페이지 → 방장 본인 행만(userId 필터)
// 그룹은 시드(perf/fine-ledger/seed.sql)의 2,000개 중에서 고르고, 요청자는 그 그룹의 방장((g-1)*10+1)이다.
// 그룹 순서는 반복 번호로 정해지는 고정된 무작위 순서라, 두 버전이 같은 그룹을 같은 순서로 요청한다.
//
// 환경 변수
//   BASE_URL     예: http://127.0.0.1:18080
//   JWT_SECRET   앱과 같은 HS256 키 (run.sh 가 실행마다 새로 만든다)
//   RATE         측정 구간의 초당 반복 수 (요청은 약 4배). constant-arrival-rate 로 고정한다
//   DURATION     측정 시간 (예: 30s)
//   VUS          동시에 요청을 보낼 수 있는 가상 사용자 수(미리 모두 만든다). 모두 응답을 기다리는 중이면 k6 가 반복을 버린다
//   SUMMARY_OUT  결과 JSON 경로
// 측정 전에 30초 동안 min(RATE, 20) 회/초로 워밍업한다. 워밍업 요청은 결과에서 뺀다.
// 측정 구간이 끝나면 진행 중인 반복을 기다리지 않고 끊는다(gracefulStop 0). 그래서 완료 요청 수 / 측정 시간 = 실제 처리량이다.
// 끊긴 반복의 요청은 지연·실패·버린 반복 어디에도 잡히지 않는다. 그래서 끝까지 마친 반복을 iterations_done 으로 따로 세고,
// run.sh 가 "목표 반복 − 버린 반복 − 마친 반복" 으로 끝나지 못한 반복을 계산한다.
import http from 'k6/http';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import exec from 'k6/execution';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL;
const SECRET = __ENV.JWT_SECRET;
const RATE = Number(__ENV.RATE || 25);
const DURATION = __ENV.DURATION || '30s';
const VUS = Number(__ENV.VUS || 300);
const WARMUP_SECONDS = 30;
const GROUPS = 2000;
const NAMES = ['summary', 'ledger_first', 'ledger_cursor', 'ledger_user'];

// 다음 페이지가 없어 커서 요청을 건너뛴 반복 수. 시드가 바뀌어 요청 구성이 소리 없이 달라지는 것을 드러낸다.
const cursorSkipped = new Counter('cursor_skipped');
const iterationsDone = new Counter('iterations_done');

export const options = {
  scenarios: {
    warmup: {
      executor: 'constant-arrival-rate', rate: Math.min(RATE, 20), timeUnit: '1s',
      duration: `${WARMUP_SECONDS}s`, preAllocatedVUs: VUS, maxVUs: VUS, gracefulStop: '0s',
      tags: { phase: 'warmup' },
    },
    measure: {
      executor: 'constant-arrival-rate', startTime: `${WARMUP_SECONDS}s`, rate: RATE, timeUnit: '1s',
      duration: DURATION, preAllocatedVUs: VUS, maxVUs: VUS, gracefulStop: '0s',
      tags: { phase: 'measure' },
    },
  },
  // 측정 구간만, 엔드포인트별로도 요약하려고 하위 지표를 만든다(기준값은 항상 통과하는 값)
  thresholds: Object.assign(
    {
      'http_req_duration{phase:measure}': ['max>=0'],
      'http_req_failed{phase:measure}': ['rate>=0'],
      'http_reqs{phase:measure}': ['count>=0'],
      'checks{phase:measure}': ['rate>=0'],
      'dropped_iterations{scenario:measure}': ['count>=0'],
      'cursor_skipped{phase:measure}': ['count>=0'],
      'iterations_done{phase:measure}': ['count>=0'],
    },
    ...NAMES.map((n) => ({ [`http_req_duration{phase:measure,name:${n}}`]: ['max>=0'] })),
  ),
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

function b64url(s) {
  return encoding.b64encode(s, 'rawurl');
}

// 앱의 JwtProvider 와 같은 HS256 토큰 (sub = 사용자 id, exp). 키는 UTF-8 문자열 그대로다.
const tokens = {};
function tokenOf(userId) {
  if (!tokens[userId]) {
    const now = Math.floor(Date.now() / 1000);
    const header = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
    const payload = b64url(JSON.stringify({ sub: String(userId), iat: now, exp: now + 3600 }));
    const sig = crypto.hmac('sha256', SECRET, `${header}.${payload}`, 'base64rawurl');
    tokens[userId] = `${header}.${payload}.${sig}`;
  }
  return tokens[userId];
}

// 반복 번호 → 그룹 (1..GROUPS). 정수 해시라 실행마다, 버전마다 같은 순서다.
function groupOf(n) {
  let x = (n + 0x9e3779b9) | 0;
  x = Math.imul(x ^ (x >>> 16), 0x85ebca6b);
  x = Math.imul(x ^ (x >>> 13), 0xc2b2ae35);
  x ^= x >>> 16;
  return ((x >>> 0) % GROUPS) + 1;
}

// 시나리오가 시작한 시각(epoch ms). run.sh 가 이 값 + 워밍업 시간으로 측정 구간의 CPU 를 자른다.
export function setup() {
  return { t0: Date.now(), warmupMs: WARMUP_SECONDS * 1000 };
}

function get(path, bearer, name, hasRows) {
  const res = http.get(`${BASE_URL}${path}`, {
    headers: { Authorization: `Bearer ${bearer}` },
    tags: { name },
  });
  check(res, {
    [`${name} 200`]: (r) => r.status === 200,
    // 빠르기만 하고 빈 결과를 돌려주는 회귀를 거른다(시드의 모든 그룹에 원장이 있다)
    [`${name} 행 있음`]: (r) => r.status === 200 && hasRows(r),
  });
  return res;
}

const itemsPresent = (r) => (r.json('items') || []).length > 0;

export default function () {
  const n = exec.scenario.iterationInTest;
  const g = groupOf(exec.scenario.name === 'measure' ? n : n + 1000000);
  const owner = (g - 1) * 10 + 1;
  const bearer = tokenOf(owner);
  const base = `/api/v1/meeting-groups/${g}`;

  get(`${base}/fine-summary`, bearer, 'summary', (r) => (r.json('members') || []).length > 0);
  const first = get(`${base}/fine-ledger`, bearer, 'ledger_first', itemsPresent);
  const cursor = first.status === 200 ? first.json('nextCursor') : null;
  if (cursor) {
    get(`${base}/fine-ledger?cursor=${cursor}`, bearer, 'ledger_cursor', itemsPresent);
  } else {
    cursorSkipped.add(1);
  }
  get(`${base}/fine-ledger?userId=${owner}`, bearer, 'ledger_user', itemsPresent);
  iterationsDone.add(1);
}

export function handleSummary(data) {
  const out = __ENV.SUMMARY_OUT;
  return out ? { [out]: JSON.stringify(data, null, 2) } : {};
}
