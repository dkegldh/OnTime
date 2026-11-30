package com.ontime.fine.dto;

import com.ontime.fine.domain.ChargeReason;
import com.ontime.fine.domain.FineLedgerType;
import com.ontime.group.domain.FineType;

/**
 * 벌금 요약용 집계 행. 그룹의 원장을 (사용자, 유형, 사유, 회차 벌금 유형) 으로 묶은 결과다.
 *
 * @param meetingFineType 회차에 복사된 벌금 유형. 회차가 없는 행이면 null
 */
public record FineLedgerAggregate(
    Long userId,
    String nickname,
    String profileImageUrl,
    FineLedgerType type,
    ChargeReason reason,
    FineType meetingFineType,
    Long count,
    Long amountSum) {}
