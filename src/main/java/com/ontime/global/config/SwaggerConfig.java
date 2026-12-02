package com.ontime.global.config;

import com.ontime.global.auth.LoginUser;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SwaggerConfig {

  private static final String BEARER_SCHEME = "bearerAuth";

  static {
    // @LoginUser 파라미터는 요청 값이 아니므로 문서에서 숨긴다.
    SpringDocUtils.getConfig().addAnnotationsToIgnore(LoginUser.class);
  }

  @Bean
  public OpenAPI openApi() {
    // Authorize 버튼에 액세스 토큰(앞의 "Bearer " 없이)을 넣는다.
    SecurityScheme bearer =
        new SecurityScheme()
            .type(SecurityScheme.Type.HTTP)
            .scheme("bearer")
            .bearerFormat("JWT")
            .description("POST /api/v1/auth/token 또는 /api/v1/auth/reissue 로 받은 액세스 토큰");
    return new OpenAPI()
        .info(new Info().title("OnTime API").version("v1"))
        .components(new Components().addSecuritySchemes(BEARER_SCHEME, bearer))
        .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
  }
}
