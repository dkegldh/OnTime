package com.ontime.place.config;

import java.time.Duration;

/** 요청 스레드를 잠시 멈춘다. 테스트에서 실제로 기다리지 않고 Clock 만 옮기도록 빈으로 둔다. */
@FunctionalInterface
public interface Sleeper {

  void sleep(Duration duration) throws InterruptedException;
}
