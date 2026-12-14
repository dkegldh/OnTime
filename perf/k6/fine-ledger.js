// 벌금 조회 API 부하 테스트 (#88). perf/k6/run.sh 가 환경 변수를 넘겨 실행한다.
//
// 한 번의 반복(iteration) = 한 사용자가 벌금 화면을 여는 흐름:
//   요약 → 원장 첫 페이지 → 그 페이지의 nextCursor 로 다음 페이지 → 방장 본인 행만(userId 필터)
// 그룹은 시드(perf/fine-ledger/seed.sql)의 2,000개 중 무작위로 고르고, 요청자는 그 그룹의 방장((g-1)*10+1)이다.
//
// 환경 변수
//   BASE_URL     예: http://127.0.0.1:18080
//   JWT_SECRET   앱과 같은 HS256 키 (run.sh 가 실행마다 새로 만든다)
//   RATE         초당 반복 수 (요청은 약 4배). 이 값으로 고정해 DURATION 동안 잰다(constant-arrival-rate)
//   DURATION     측정 시간 (예: 30s)
//   SUMMARY_OUT  결과 JSON 경로
// 측정 전에 60초 동안 초당 20회로 워밍업한다(JIT, 커넥션 풀, 준비문 계획). 워밍업 요청은 결과에서 뺀다.
import http from 'k6/http';
import crypto from 'k6/crypto';
import encoding from 'k6/encoding';
import { check } from 'k6';


const BASE_URL = __ENV.BASE_URL;
const SECRET = __ENV.JWT_SECRET;
const RATE = Number(__ENV.RATE || 25);
const DURATION = __ENV.DURATION || '30s';
const GROUPS = 2000;

const NAMES = ['summary', 'ledger_first', 'ledger_cursor', 'ledger_user'];

export const options = {
  discardResponseBodies: false,
  scenarios: {
    warmup: {
      executor: 'constant-arrival-rate', rate: 20, timeUnit: '1s', duration: '60s',
      preAllocatedVUs: 20, maxVUs: 200, tags: { phase: 'warmup' },
    },
    measure: {
      executor: 'constant-arrival-rate', startTime: '60s', rate: RATE, timeUnit: '1s',
      duration: DURATION, preAllocatedVUs: 50, maxVUs: 1000, tags: { phase: 'measure' },
    },
  },
  // 워밍업을 빼고 측정 구간만, 엔드포인트별로도 요약하려고 하위 지표를 만든다(기준값은 항상 통과하는 값)
  thresholds: Object.assign(
    {
      'http_req_duration{phase:measure}': ['max>=0'],
      'http_req_failed{phase:measure}': ['rate>=0'],
      'http_reqs{phase:measure}': ['count>=0'],
      'dropped_iterations': ['count>=0'],
    },
    ...NAMES.map((n) => ({ [`http_req_duration{phase:measure,name:${n}}`]: ['max>=0'] })),
  ),
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

function b64url(s) {
  return encoding.b64encode(s, 'rawurl');
}

// 앱의 JwtProvider 와 같은 HS256 토큰 (sub = 사용자 id). 키는 UTF-8 문자열 그대로다.
function token(userId, now) {
  const header = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const payload = b64url(JSON.stringify({ sub: String(userId), iat: now, exp: now + 3 * 3600 }));
  const sig = crypto.hmac('sha256', SECRET, `${header}.${payload}`, 'base64rawurl');
  return `${header}.${payload}.${sig}`;
}

export function setup() {
  const now = Math.floor(Date.now() / 1000);
  const tokens = [];
  for (let g = 1; g <= GROUPS; g++) {
    tokens.push(token((g - 1) * 10 + 1, now));
  }
  return { tokens };
}

function get(path, bearer, name) {
  const res = http.get(`${BASE_URL}${path}`, {
    headers: { Authorization: `Bearer ${bearer}` },
    tags: { name },
  });
  check(res, { [`${name} 200`]: (r) => r.status === 200 });
  return res;
}

export default function (data) {
  const g = Math.floor(Math.random() * GROUPS) + 1;
  const bearer = data.tokens[g - 1];
  const owner = (g - 1) * 10 + 1;
  const base = `/api/v1/meeting-groups/${g}`;

  get(`${base}/fine-summary`, bearer, 'summary');
  const first = get(`${base}/fine-ledger`, bearer, 'ledger_first');
  let cursor = null;
  try {
    cursor = first.json('nextCursor');
  } catch (e) {
    cursor = null;
  }
  if (cursor) {
    get(`${base}/fine-ledger?cursor=${cursor}`, bearer, 'ledger_cursor');
  }
  get(`${base}/fine-ledger?userId=${owner}`, bearer, 'ledger_user');
}

export function handleSummary(data) {
  const out = __ENV.SUMMARY_OUT;
  const result = {};
  if (out) {
    result[out] = JSON.stringify(data, null, 2);
  }
  return result;
}
