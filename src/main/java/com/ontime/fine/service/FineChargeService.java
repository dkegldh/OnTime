package com.ontime.fine.service;

import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.domain.FineLedgerType;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.meeting.domain.Attendance;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 지각/결석 벌금 부과. 지각/결석 스케줄러가 회차 트랜잭션 안에서 호출한다. (부과는 스케줄러만 한다)
 *
 * <p>호출한 트랜잭션에 참여해야 한다. 부과와 상태 전이가 함께 커밋되거나 함께 롤백되어야, 전이가 롤백됐는데 잘못된 CHARGE 만 남아
 * 올바른 부과를 영구히 막는 일이 없다.
 *
 * <p>이 서비스 안에서는 호출한 쪽의 변경(참석 행 전이, 회차 상태)을 트랜잭션 중간에 DB로 내보내지 않는다. 이미 부과된 행을 거르는
 * 조회는 원장 테이블만 보고, 방어로 flush 모드 COMMIT 을 준다. (그 UPDATE 들이 먼저 나가면 행 잠금을 커밋까지 쥐어 같은 행의 도착
 * 요청이 스케줄러 커밋까지 기다린다. {@code AttendanceDeadlineConcurrencyTest} 의 {@code *_noMidTransactionFlush},
 * {@code schedulerAtAbsentReadBeforeArriveCommit_*} 가 지킨다)
 *
 * <p>중복은 두 겹으로 막는다: 이미 CHARGE 가 있는 참석 행을 거르고, 그래도 겹치면(검사와 저장 사이의 경합) 부분 유니크 인덱스
 * {@value FineLedger#UNIQUE_CHARGE_PER_ATTENDANCE} 가 저장을 거절해 회차 트랜잭션 전체가 롤백된다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FineChargeService {

  private final FineLedgerRepository fineLedgerRepository;

  /**
   * 결과가 확정된 참석 행(LATE_ARRIVED, ABSENT) 중 아직 지각/결석 CHARGE 가 없는 행마다 CHARGE 를 하나씩 기록한다. 호출한
   * 트랜잭션에 참여한다.
   *
   * @param confirmed 확정된 참석 행. 다른 상태가 섞이면 {@link IllegalStateException}
   * @param now 부과를 판정한 서버 시각
   */
  @Transactional
  public void chargeConfirmed(List<Attendance> confirmed, Instant now) {
    if (confirmed.isEmpty()) {
      // 빈 IN 목록 조회를 피한다
      return;
    }
    Set<Long> alreadyCharged =
        fineLedgerRepository.findAttendanceIdsWithType(
            FineLedgerType.CHARGE, confirmed.stream().map(Attendance::getId).toList());
    List<FineLedger> charges =
        confirmed.stream()
            .filter(attendance -> !alreadyCharged.contains(attendance.getId()))
            .map(attendance -> FineLedger.charge(attendance, now))
            .toList();
    fineLedgerRepository.saveAll(charges);
  }
}
