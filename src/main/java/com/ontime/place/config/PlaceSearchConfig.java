package com.ontime.place.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(PlaceSearchProperties.class)
public class PlaceSearchConfig {

  @Bean
  Sleeper sleeper() {
    return duration -> Thread.sleep(duration.toMillis());
  }
}
