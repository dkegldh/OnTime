package com.ontime;

import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgresContainer() {
    return new PostgreSQLContainer(DockerImageName.parse("postgres:18"));
  }

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redisContainer() {
    return new GenericContainer<>(DockerImageName.parse("redis:7.4")).withExposedPorts(6379);
  }

  /**
   * 테스트용 JWT 서명 키. 설정 파일에 비밀값을 적지 않도록 컨텍스트를 띄울 때마다 랜덤으로 만든다. 셸의 {@code JWT_SECRET_KEY}
   * 보다 우선한다.
   */
  @Bean
  DynamicPropertyRegistrar jwtSecretRegistrar() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    String secret = Base64.getEncoder().encodeToString(bytes);
    return registry -> registry.add("jwt.secret", () -> secret);
  }

}
