package com.ontime.global.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** {@code @Scheduled} 작업을 켠다. 개별 스케줄러는 자기 프로퍼티로 등록 여부를 정한다. */
@Configuration
@EnableScheduling
public class SchedulingConfig {}
