#!/bin/sh
# 이미지 진입점 (#103). prod 프로필이면 필수 환경 변수가 모두 있는지 먼저 확인하고, 없으면 시작하지 않는다.
#
# Spring Boot 는 @ConfigurationProperties 로 묶는 값(OAuth 클라이언트, DB 접속 정보 등)의 ${...} 를 풀지 못하면
# 실패하지 않고 글자 그대로("${GOOGLE_CLIENT_ID}") 넣는다. 그래서 OAuth 값이 빠져도 애플리케이션은 뜨고,
# 로그인할 때에야 드러난다. 여기서 막는다.
#
# 목록은 application.yaml·application-prod.yaml 에서 기본값 없이 쓰는 환경 변수와 같아야 한다.
# scripts/docker-smoke-test.sh 가 yaml 에서 목록을 뽑아, 하나씩 빼고 띄워 여기서 막히는지 확인한다.
set -eu

# 한 줄, 공백으로 구분한다. (실행 확인 스크립트가 이 줄을 그대로 읽는다)
REQUIRED_ENV="DB_URL DB_USERNAME DB_PASSWORD REDIS_HOST FRONTEND_URL JWT_SECRET_KEY GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET KAKAO_CLIENT_ID KAKAO_CLIENT_SECRET"

case ",${SPRING_PROFILES_ACTIVE:-}," in
  *,prod,*)
    missing=""
    for name in $REQUIRED_ENV; do
      eval "value=\${$name:-}"
      if [ -z "$value" ]; then
        missing="$missing $name"
      fi
    done
    if [ -n "$missing" ]; then
      echo "필수 환경 변수가 없습니다:$missing (README \"Docker 이미지\" 의 환경 변수 표 참고)" >&2
      exit 1
    fi
    ;;
esac

exec java -jar application.jar "$@"
