package com.ontime.fine.repository;

import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.domain.FineLedgerType;
import jakarta.persistence.QueryHint;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * 벌금 원장. append-only 라 {@code JpaRepository} 대신 {@link Repository} 를 상속해 저장과 조회만 연다. (delete 계열
 * 메서드가 아예 없다)
 */
public interface FineLedgerRepository extends Repository<FineLedger, Long> {

  FineLedger save(FineLedger ledger);

  <S extends FineLedger> List<S> saveAll(Iterable<S> ledgers);

  Optional<FineLedger> findById(Long id);

  /**
   * {@code attendanceIds} 중 이미 {@code type} 행이 있는 참석 행 id. 지각/결석 CHARGE 중복을 거를 때 쓴다.
   *
   * <p>flush 모드를 COMMIT 으로 둔다(방어). 원장만 읽으므로 영속성 컨텍스트의 변경을 먼저 내보낼 필요가 없다. 지금 쿼리는 원장
   * 테이블만 보므로 AUTO 여도 Hibernate 가 flush 를 건너뛰지만, 쿼리가 참석 테이블을 조인하게 바뀌면 스케줄러가 방금 바꾼 참석 행
   * UPDATE 가 트랜잭션 중간에 나가 같은 행의 도착 요청이 스케줄러 커밋까지 기다리게 된다.
   */
  @QueryHints(@QueryHint(name = "org.hibernate.flushMode", value = "COMMIT"))
  @Query(
      """
      select l.attendance.id from FineLedger l
      where l.type = :type and l.attendance.id in :attendanceIds
      """)
  Set<Long> findAttendanceIdsWithType(
      @Param("type") FineLedgerType type,
      @Param("attendanceIds") Collection<Long> attendanceIds);

  /** 회차의 원장 행을 기록 순으로. */
  @Query("select l from FineLedger l where l.meeting.id = :meetingId order by l.id asc")
  List<FineLedger> findByMeetingId(@Param("meetingId") Long meetingId);
}
