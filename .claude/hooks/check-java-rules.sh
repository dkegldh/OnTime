#!/usr/bin/env bash
# PostToolUse(Edit|Write): 방금 수정된 파일에서 문자열로 잡을 수 있는 규칙 위반을 찾는다.
# 위반이 있으면 exit 2 → stderr 가 Claude에게 전달되어 바로 고치게 된다.
# (dirty checking 으로 원장을 바꾸는 것처럼 문자열로 못 잡는 규칙은 code-reviewer 에이전트가 본다)
set -uo pipefail
command -v jq >/dev/null 2>&1 || exit 0

file=$(jq -r '.tool_input.file_path // empty')
[[ -n "$file" && -f "$file" ]] || exit 0

errs=()

# 주석 줄을 제외하고 패턴을 찾는다. 결과: "라인번호:내용"
find_code() {
  grep -nE "$@" -- "$file" 2>/dev/null | grep -vE '^[0-9]+:[[:space:]]*(//|\*|/\*)' | head -5
}
# 설정 파일(YAML/properties)용: # 주석 줄도 뺀다. (주석을 먼저 빼고 자른다. 자른 뒤에 빼면 앞쪽 주석에 실제 위반이 가려진다)
find_config() {
  grep -nE "$@" -- "$file" 2>/dev/null | grep -vE '^[0-9]+:[[:space:]]*(//|\*|/\*|#)' | head -5
}
add() { # $1 = 메시지, $2 = 매칭 결과
  [[ -n "$2" ]] && errs+=("- $1"$'\n'"$(sed 's/^/    L/' <<<"$2")")
}

case "$file" in
  *.java)
    add "현재 시각은 주입받은 Clock으로 구하세요: Instant.now(clock). (테스트는 Clock.fixed)" \
      "$(find_code '(Instant|LocalDateTime|LocalDate|LocalTime|ZonedDateTime|OffsetDateTime)\.now\(\)|System\.currentTimeMillis\(\)')"

    if [[ "$file" == */src/main/* ]]; then
      add "@Setter 금지. 상태 변경은 의미 있는 이름의 메서드로 하세요. (예: attendance.depart(now))" \
        "$(find_code '@Setter')"
      add "금액은 long(원 단위)으로 다룹니다. double/float 금지." \
        "$(find_code -i '(double|float)[[:space:]]+[a-z_]*(amount|fine|balance|price|fee)')"
    fi

    add "@Disabled 로 테스트를 끄지 마세요. 실패 원인을 먼저 사용자에게 알려주세요." \
      "$(find_code '@Disabled')"

    add "fine_ledger 는 append-only 입니다. UPDATE/DELETE 대신 WAIVE/PAYMENT 행을 추가하세요." \
      "$(find_code -i '(update|delete[[:space:]]+from)[[:space:]]+(fine_ledger|FineLedger)([^A-Za-z_]|$)|fineLedgerRepository\.delete')"
    if [[ "$(basename -- "$file")" == FineLedgerRepository.java ]]; then
      add "FineLedgerRepository 에 @Modifying 쿼리를 두지 마세요. (원장은 append-only)" \
        "$(find_code '@Modifying')"
    fi

    add "Spring Boot 4: @MockBean/@SpyBean 대신 @MockitoBean/@MockitoSpyBean 을 쓰세요." \
      "$(find_code '@(MockBean|SpyBean)([^A-Za-z]|$)')"
    add "Jackson 3: com.fasterxml.jackson.databind 대신 tools.jackson.databind 패키지를 쓰세요." \
      "$(find_code 'import[[:space:]]+com\.fasterxml\.jackson\.(databind|core)')"
    add "RestTemplate 대신 RestClient 를 쓰세요." \
      "$(find_code 'RestTemplate')"
    ;;

  */application*.yml | */application*.yaml | */application*.properties)
    name=$(basename -- "$file")
    if [[ "$name" != *test* ]]; then
      add "비밀값을 설정 파일에 직접 적지 마세요. 환경 변수로 받으세요: \${JWT_SECRET}" \
        "$(find_code -i '(password|secret|client-secret|secret-key|api-key)[[:space:]]*[:=][[:space:]]*[^[:space:]$#]' | grep -v '\${' || true)"
    fi
    # 스키마는 Flyway 가 만든다(#67). local/test 프로필도 예외가 아니다: local 이 공통 설정의 validate 를 update 로 덮으면
    # Hibernate 가 Flyway 몰래 스키마를 바꿔, 마이그레이션에 빠진 변경이 로컬에서만 돌아가는 것처럼 보인다.
    add "ddl-auto 는 모든 환경에서 validate 입니다. 스키마 변경은 새 Flyway 마이그레이션(db/migration/V{n}__설명.sql)으로 하세요." \
      "$(find_config -i '(ddl-auto|hbm2ddl\.auto)[[:space:]]*[:=][[:space:]]*(update|create)')"
    ;;

  */src/main/resources/db/migration/*.sql)
    # develop 에 들어간 마이그레이션은 팀 DB와 다른 로컬 DB에 이미 적용됐다. 고치면 Flyway 체크섬이 달라져 애플리케이션이 뜨지 않는다.
    # (아직 develop 에 없는, 이 브랜치에서 새로 만든 파일은 고쳐도 된다)
    # 한계: 로컬의 origin/develop 기준이라 fetch 하지 않았거나 remote 이름이 다르면 검사하지 않고 통과한다.
    # Edit/Write 에만 걸리므로 Bash(sed -i, rm, git mv)로 고치는 것은 막지 못한다.
    dir=$(dirname -- "$file")
    # 저장소 기준 상대 경로는 git 에게 받는다. (/tmp 와 /private/tmp 같은 심볼릭 링크 경로도 맞게 계산된다)
    prefix=$(git -C "$dir" rev-parse --show-prefix 2>/dev/null) || prefix=""
    root=$(git -C "$dir" rev-parse --show-toplevel 2>/dev/null) || root=""
    if [[ -n "$root" ]]; then
      rel="$prefix$(basename -- "$file")"
      if git -C "$root" cat-file -e "origin/develop:$rel" 2>/dev/null \
        && ! git -C "$root" diff --quiet origin/develop -- "$rel" 2>/dev/null; then
        errs+=("- develop 에 들어간(이미 적용된) 마이그레이션은 고치지 마세요. git checkout origin/develop -- $rel 로 되돌리고, 바꿀 내용은 새 파일(V{다음 번호}__설명.sql)로 추가하세요.")
      fi
    fi
    ;;
esac

if ((${#errs[@]} > 0)); then
  {
    echo "[check-java-rules] $file 에서 CLAUDE.md 규칙 위반을 찾았습니다. 고친 뒤 계속하세요."
    printf '%s\n' "${errs[@]}"
  } >&2
  exit 2
fi
exit 0
