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
   *
   * <p>실행 계획 때문에 정한 모양 (#86, docs/perf/fine-ledger-index.md):
   *
   * <ul>
   *   <li>WAIVE 는 원래 CHARGE 의 그룹을 복사하므로({@code FineLedger.waive}, {@code FineLedgerTest} 가
   *       확인) {@code w.group = l.group} 이 항상 참이다. 이 조건이 있어야 그룹의 WAIVE 만 읽는다({@code
   *       idx_fine_ledger_waive_group_ref}). 없으면 전체 WAIVE 를 처음부터 읽는다. 이 전제가 깨져 그룹이 다른 WAIVE 가 생기면,
   *       요약은 그 CHARGE 를 면제되지 않은 것으로 세고 잔액({@link #balanceOf})은 면제를 빼므로 둘이 어긋난다.
   *   <li>사용자 정보는 users 와 join 하지 않고 사용자별 서브쿼리로 읽는다. join 하면 플래너가 {@code GROUP BY}
   *       정렬에 맞춰 users 를 PK 처음부터 읽는 merge join 을 골라, 사용자 id 가 큰(최근 가입한) 그룹일수록 users 전체를 읽었다.
   * </ul>
   */
  @Query(
      """
      select new com.ontime.fine.dto.FineLedgerAggregate(
          l.user.id,
          (select u.nickname from User u where u.id = l.user.id),
          (select u.profileImageUrl from User u where u.id = l.user.id),
          l.type, l.reason, m.fineRule.fineType,
          case when w.id is null then false else true end,
          count(l), sum(l.amount))
      from FineLedger l left join l.meeting m
      left join FineLedger w
        on w.refLedger = l and w.type = com.ontime.fine.domain.FineLedgerType.WAIVE
          and w.group = l.group
      where l.group.id = :groupId
      group by l.user.id, l.type, l.reason, m.fineRule.fineType,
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
   *
   * <p>사용자 조건은 users 쪽({@code u.id})이 아니라 원장의 외래 키 컬럼({@code fk(l.user)}, SQL 의 {@code user_id})에
   * 건다 (#86). 준비문 일반 계획(generic plan)은 값을 모른 채 {@code (:userId is null or ...)} 를 접지 못하는데, 조건이
   * users 에 있으면 users 전체를 읽어 해시 테이블을 만들었다. ({@code l.user.id} 로 쓰면 Hibernate 가 join 한 {@code u.id}
   * 로 바꿔 버린다)
   */
  @Query(
      """
      select new com.ontime.fine.dto.FineLedgerItem(
          l.id, l.type, l.reason, l.amount, u.id, u.nickname, m.id, m.meetingAt, r.id, l.createdAt)
      from FineLedger l join l.user u left join l.meeting m left join l.refLedger r
      where l.group.id = :groupId
        and (:userId is null or fk(l.user) = :userId)
        and (:cursor is null or l.id < :cursor)
      order by l.id desc
      """)
  List<FineLedgerItem> findPageByGroupId(
      @Param("groupId") Long groupId,
      @Param("userId") Long userId,
      @Param("cursor") Long cursor,
      Limit limit);
}
