package com.ontime.fine.repository;

import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.domain.FineLedgerType;
import com.ontime.fine.dto.FineLedgerAggregate;
import com.ontime.fine.dto.FineLedgerItem;
import jakarta.persistence.QueryHint;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Limit;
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

  /** 저장하고 바로 flush 한다. 제약 위반을 저장한 곳에서 잡을 때 쓴다. */
  FineLedger saveAndFlush(FineLedger ledger);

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

  /**
   * 그룹 원장을 (사용자, 유형, 사유, 회차 벌금 유형, 면제 여부) 로 묶어 행 수와 금액 합을 센다. 벌금 요약에 쓴다. 회차가 없는
   * 행(PAYMENT)도 빠지지 않도록 회차는 left join 한다.
   *
   * <p>면제 여부는 그 행을 가리키는 WAIVE 가 있는지다(CHARGE 에만 의미가 있다). CHARGE 당 WAIVE 는 하나라(부분 유니크 인덱스)
   * left join 이 행을 늘리지 않는다.
   */
  @Query(
      """
      select new com.ontime.fine.dto.FineLedgerAggregate(
          u.id, u.nickname, u.profileImageUrl, l.type, l.reason, m.fineRule.fineType,
          case when w.id is null then false else true end,
          count(l), sum(l.amount))
      from FineLedger l join l.user u left join l.meeting m
      left join FineLedger w
        on w.refLedger = l and w.type = com.ontime.fine.domain.FineLedgerType.WAIVE
      where l.group.id = :groupId
      group by u.id, u.nickname, u.profileImageUrl, l.type, l.reason, m.fineRule.fineType,
          case when w.id is null then false else true end
      """)
  List<FineLedgerAggregate> aggregateByGroupId(@Param("groupId") Long groupId);

  /** 면제 대상 조회용. 응답에 쓰는 사용자와 회차를 같이 읽는다. */
  @Query("select l from FineLedger l join fetch l.user left join fetch l.meeting where l.id = :id")
  Optional<FineLedger> findWithUserById(@Param("id") Long id);

  /** {@code chargeId} 를 면제한 WAIVE 행이 있는지. */
  @Query(
      """
      select count(l) > 0 from FineLedger l
      where l.refLedger.id = :chargeId
        and l.type = com.ontime.fine.domain.FineLedgerType.WAIVE
      """)
  boolean existsWaiveByChargeId(@Param("chargeId") Long chargeId);

  /**
   * 그룹에서 사용자의 잔액: {@code CHARGE 합 − WAIVE 합 − PAYMENT 합}. 원장 행이 없으면 0. 요약({@code FineTally})과 같은
   * 계산이다.
   */
  @Query(
      """
      select coalesce(sum(
          case when l.type = com.ontime.fine.domain.FineLedgerType.CHARGE
               then l.amount else -l.amount end), 0)
      from FineLedger l
      where l.group.id = :groupId and l.user.id = :userId
      """)
  long balanceOf(@Param("groupId") Long groupId, @Param("userId") Long userId);

  /**
   * 그룹 원장을 id 내림차순(최신순)으로 {@code cursor} 다음부터 조회한다. {@code userId} 가 있으면 그 사용자의 행만.
   */
  @Query(
      """
      select new com.ontime.fine.dto.FineLedgerItem(
          l.id, l.type, l.reason, l.amount, u.id, u.nickname, m.id, m.meetingAt, r.id, l.createdAt)
      from FineLedger l join l.user u left join l.meeting m left join l.refLedger r
      where l.group.id = :groupId
        and (:userId is null or u.id = :userId)
        and (:cursor is null or l.id < :cursor)
      order by l.id desc
      """)
  List<FineLedgerItem> findPageByGroupId(
      @Param("groupId") Long groupId,
      @Param("userId") Long userId,
      @Param("cursor") Long cursor,
      Limit limit);
}
