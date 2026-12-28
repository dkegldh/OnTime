# syntax=docker/dockerfile:1

# 1단계: jar 빌드. 테스트는 CI 의 test job(./gradlew check)이 돌리므로 여기서는 bootJar 만 만든다.
FROM eclipse-temurin:17-jdk AS build
WORKDIR /workspace

# 빌드 설정과 Gradle wrapper 를 먼저 복사해, 소스만 바뀌면 의존성 내려받기 레이어를 다시 쓴다.
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon dependencies > /dev/null

COPY src src
# bootJar 만 실행하므로 build/libs 에는 실행 가능한 jar 하나만 생긴다. (plain jar 는 jar 태스크가 만듦)
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon bootJar \
    && cp build/libs/*.jar application.jar \
    && java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# 2단계: 실행. 자주 바뀌지 않는 레이어부터 복사해, 코드만 바뀌면 application 레이어만 새로 받는다.
FROM eclipse-temurin:17-jre
WORKDIR /application

RUN groupadd --system ontime && useradd --system --gid ontime --no-create-home ontime

COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./

USER ontime

# 운영 프로필이 기본이다. 접속 정보와 비밀값은 실행할 때 환경 변수로 준다. (README "Docker 이미지" 참고)
ENV SPRING_PROFILES_ACTIVE=prod
# 컨테이너 메모리 한도를 기준으로 힙 크기를 정한다. 실행할 때 JAVA_TOOL_OPTIONS 로 덮어쓸 수 있다.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "application.jar"]
