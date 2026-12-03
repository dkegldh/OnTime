package com.ontime.fine.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 납부 기록 요청. 실제 결제가 아니라 방장이 받은 돈을 적는 기록이다.
 *
 * @param userId 납부한 사용자. 그룹을 나간 사용자여도 잔액이 남아 있으면 된다
 * @param amount 원 단위, 1 이상. 그 사용자의 현재 잔액을 넘을 수 없다
 */
public record RecordPaymentRequest(@NotNull Long userId, @NotNull @Positive Long amount) {}
