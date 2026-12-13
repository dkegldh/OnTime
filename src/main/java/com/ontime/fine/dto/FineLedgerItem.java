package com.ontime.fine.dto;

import com.ontime.fine.domain.ChargeReason;
import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.domain.FineLedgerType;
import com.ontime.meeting.domain.Meeting;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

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
    @Nullable ChargeReason reason,
    long amount,
    Long userId,
    String nickname,
    @Nullable Long meetingId,
    @Nullable Instant meetingAt,
    @Nullable Long refLedgerId,
    Instant createdAt) {

  /** 원장 행에서 만든다. 사용자와 회차는 트랜잭션 안에서 읽는다. */
  public static FineLedgerItem from(FineLedger ledger) {
    Meeting meeting = ledger.getMeeting();
    FineLedger ref = ledger.getRefLedger();
    return new FineLedgerItem(
        ledger.getId(),
        ledger.getType(),
        ledger.getReason(),
        ledger.getAmount(),
        ledger.getUser().getId(),
        ledger.getUser().getNickname(),
        meeting == null ? null : meeting.getId(),
        meeting == null ? null : meeting.getMeetingAt(),
        ref == null ? null : ref.getId(),
        ledger.getCreatedAt());
  }
}
