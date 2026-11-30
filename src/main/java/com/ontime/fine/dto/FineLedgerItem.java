package com.ontime.fine.dto;

import com.ontime.fine.domain.ChargeReason;
import com.ontime.fine.domain.FineLedgerType;
import java.time.Instant;

/**
 * 원장 내역 한 항목.
 *
 * @param id 원장 행 id. 커서로 쓴다
 * @param reason CHARGE 의 사유. CHARGE 가 아니면 null
 * @param meetingId 회차 id. 회차가 없는 행이면 null
 * @param meetingAt 회차 약속 일시. 회차가 없는 행이면 null
 * @param refLedgerId WAIVE 가 면제하는 원래 행 id. 아니면 null
 * @param createdAt 기록 시각 (CHARGE 는 부과를 판정한 서버 시각)
 */
public record FineLedgerItem(
    Long id,
    FineLedgerType type,
    ChargeReason reason,
    long amount,
    Long userId,
    String nickname,
    Long meetingId,
    Instant meetingAt,
    Long refLedgerId,
    Instant createdAt) {}
