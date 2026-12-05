package com.ontime.meeting.repository;

import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.MeetingSummary;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MeetingRepository extends JpaRepository<Meeting, Long> {

  /** 상세 응답에 그룹 이름과 삭제 여부가 필요하므로 그룹을 같이 읽는다. */
  @Query("select m from Meeting m join fetch m.group where m.id = :id")
  Optional<Meeting> findWithGroupById(@Param("id") Long id);

  /**
   * 그룹의 아직 시작하지 않은 회차. "시작 전" = SCHEDULED 이고 약속 일시가 {@code now} 보다 뒤 (정각부터는 시작).
   *
   * <p>{@link AttendanceRepository#deleteUpcoming} 의 서브쿼리와 반드시 같은 조건이어야 한다.
   */
  @Query(
      """
      select m from Meeting m
      where m.group.id = :groupId
        and m.status = :status
        and m.meetingAt > :now
      """)
  List<Meeting> findUpcoming(
      @Param("groupId") Long groupId,
      @Param("status") MeetingStatus status,
      @Param("now") Instant now);

  /**
   * 그룹에 진행 중인 회차가 있는지. "진행 중" = 시작했고(약속 일시가 {@code now} 와 같거나 앞섬) 아직 CLOSED가 아닌 회차, 곧
   * CLOSED도 아니고 {@link #findUpcoming} 의 "시작 전"도 아닌 회차다.
   *
   * <p>스케줄러가 아직 ONGOING으로 바꾸지 않은 SCHEDULED 회차도 약속 일시로 판단해 포함한다. 그래서 결과가 스케줄러의 진행
   * 여부(커밋 전인 시작 처리 포함)에 좌우되지 않는다. ONGOING은 약속 일시와 관계없이 포함한다.
   */
  @Query(
      """
      select case when count(m) > 0 then true else false end
      from Meeting m
      where m.group.id = :groupId
        and (m.status = :ongoing or (m.status = :scheduled and m.meetingAt <= :now))
      """)
  boolean existsInProgress(
      @Param("groupId") Long groupId,
      @Param("ongoing") MeetingStatus ongoing,
      @Param("scheduled") MeetingStatus scheduled,
      @Param("now") Instant now);

  /** 그룹의 회차를 id 오름차순으로 {@code cursor} 다음부터 조회한다. 요청자의 참석 상태를 같이 담는다. */
  @Query(
      """
      select new com.ontime.meeting.dto.MeetingSummary(
          m.id, m.meetingAt, m.status, m.place.name, a.status)
      from Meeting m
      left join Attendance a on a.meeting = m and a.user.id = :userId
      where m.group.id = :groupId
        and (:cursor is null or m.id > :cursor)
      order by m.id asc
      """)
  List<MeetingSummary> findPageByGroupId(
      @Param("groupId") Long groupId,
      @Param("userId") Long userId,
      @Param("cursor") Long cursor,
      Limit limit);

  /**
   * 지각/결석 스케줄러가 처리할 회차 id. 상태가 {@code statuses}(SCHEDULED, ONGOING) 중 하나이고 시작한(약속 일시가
   * {@code now} 와 같거나 앞선) 회차다. 삭제된 그룹의 회차는 조회에서 없는 회차로 취급하므로 처리하지 않는다.
   */
  @Query(
      """
      select m.id from Meeting m
      where m.status in :statuses
        and m.meetingAt <= :now
        and m.group.deletedAt is null
      order by m.id asc
      """)
  List<Long> findIdsToProcess(
      @Param("statuses") Collection<MeetingStatus> statuses, @Param("now") Instant now);

  /**
   * 회차를 {@code SELECT ... FOR UPDATE} 로 읽는다. 지각/결석 스케줄러가 회차 하나를 처리하는 동안 다른 인스턴스의 처리를 기다리게
   * 한다. (meetings 에는 {@code @Version} 이 없어, 잠그지 않으면 늦게 커밋한 쪽이 CLOSED를 ONGOING으로 덮어쓸 수 있다)
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select m from Meeting m join fetch m.group where m.id = :id")
  Optional<Meeting> findByIdForUpdate(@Param("id") Long id);
}
