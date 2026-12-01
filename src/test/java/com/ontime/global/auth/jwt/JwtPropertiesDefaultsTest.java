package com.ontime.global.auth.jwt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * 프로필 없이 기본 설정 파일(application.yaml)만 읽었을 때의 값. 통합 테스트는 local 프로필이라 쿠키 Secure 가 꺼져 있으므로,
 * 운영 기본값은 여기서 따로 고정한다.
 */
class JwtPropertiesDefaultsTest {

  private static JwtProperties defaults() throws Exception {
    List<PropertySource<?>> sources =
        new YamlPropertySourceLoader()
            .load("application.yaml", new ClassPathResource("application.yaml"));
    return new Binder(ConfigurationPropertySources.from(sources))
        .bind("jwt", JwtProperties.class)
        .get();
  }

  @Test
  @DisplayName("운영 기본값은 리프레시 쿠키 Secure=true 다 (로컬 프로필만 false 로 덮어씀)")
  void defaults_refreshCookieSecure() throws Exception {
    assertThat(defaults().refreshCookieSecure()).isTrue();
  }

  @Test
  @DisplayName("기본 유효기간은 액세스 30분, 리프레시 14일이다")
  void defaults_validities() throws Exception {
    // when
    JwtProperties properties = defaults();

    // then
    assertThat(properties.accessTokenValidity()).isEqualTo(Duration.ofMinutes(30));
    assertThat(properties.refreshTokenValidity()).isEqualTo(Duration.ofDays(14));
  }

  @Test
  @DisplayName("비밀키는 설정 파일에 값이 아니라 JWT_SECRET_KEY 환경 변수 자리표시자로만 있다")
  void defaults_secretIsEnvPlaceholder() throws Exception {
    assertThat(defaults().secret()).isEqualTo("${JWT_SECRET_KEY}");
  }
}
