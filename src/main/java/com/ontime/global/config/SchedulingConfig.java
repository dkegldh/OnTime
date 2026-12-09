package com.ontime.global.config;

import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * {@code @Scheduled} 작업과 다중 인스턴스 잠금(ShedLock)을 켠다. 개별 스케줄러는 자기 프로퍼티로 등록 여부를 정한다.
 *
 * <p>{@code @SchedulerLock} 이 붙은 작업은 같은 이름의 잠금을 얻은 인스턴스 하나만 실행하고, 나머지는 기다리지 않고 건너뛴다.
 * 잠금은 {@code shedlock} 테이블(V2 마이그레이션)에 두고, 만료 판단은 인스턴스마다 다를 수 있는 서버 시계 대신 DB 시계
 * 하나({@code usingDbTime})로 한다.
 */
@Configuration
@EnableScheduling
// 개별 작업이 lockAtMostFor 를 적지 않았을 때의 상한. 지각/결석 스케줄러는 자기 값을 적는다.
@EnableSchedulerLock(defaultLockAtMostFor = "55s")
public class SchedulingConfig {

  @Bean
  public LockProvider lockProvider(DataSource dataSource) {
    return new JdbcTemplateLockProvider(
        JdbcTemplateLockProvider.Configuration.builder()
            .withJdbcTemplate(new JdbcTemplate(dataSource))
            .usingDbTime()
            .build());
  }
}
