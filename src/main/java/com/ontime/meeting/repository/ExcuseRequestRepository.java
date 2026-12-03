package com.ontime.meeting.repository;

import com.ontime.meeting.domain.ExcuseRequest;
import com.ontime.meeting.domain.ExcuseRequestStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExcuseRequestRepository extends JpaRepository<ExcuseRequest, Long> {

  /** 승인·거절용. 권한 검사(그룹)와 응답(사용자, 회차)에 필요한 연관을 한 쿼리로 읽는다. */
  @Query(
      """
      select r from ExcuseRequest r
      join fetch r.attendance a
      join fetch a.user
      join fetch a.meeting m
      join fetch m.group
      where r.id = :id
      """)
  Optional<ExcuseRequest> findWithDetailsById(@Param("id") Long id);

  /** 취소용. 회차에서 사용자의 PENDING 신청. 참석 행당 하나다(부분 유니크 인덱스). 마감 판정에 회차가 필요해 같이 읽는다. */
  @Query(
      """
      select r from ExcuseRequest r
      join fetch r.attendance a
      join fetch a.meeting
      where a.meeting.id = :meetingId
        and a.user.id = :userId
        and r.status = com.ontime.meeting.domain.ExcuseRequestStatus.PENDING
      """)
  Optional<ExcuseRequest> findPendingByMeetingIdAndUserId(
      @Param("meetingId") Long meetingId, @Param("userId") Long userId);

  /** 참석 행에 PENDING 신청이 있는지. 마감이 지난 PENDING(응답상 EXPIRED)도 포함한다. */
  @Query(
      """
      select count(r) > 0 from ExcuseRequest r
      where r.attendance.id = :attendanceId
        and r.status = com.ontime.meeting.domain.ExcuseRequestStatus.PENDING
      """)
  boolean existsPendingByAttendanceId(@Param("attendanceId") Long attendanceId);

  /**
   * 그룹의 빠지기 신청을 id 내림차순으로 {@code cursor} 다음부터 조회한다. 사용자와 회차를 같이 읽어 N+1이 없다.
   *
   * <ul>
   *   <li>{@code status}: 저장 상태 조건. null이면 전체
   *   <li>{@code openAfter}: 이 값이 있으면 약속 시각이 이 값보다 뒤(빠지기 마감 전)인 회차만
   *   <li>{@code closedAtOrBefore}: 이 값이 있으면 약속 시각이 이 값과 같거나 앞선(빠지기 마감이 지난) 회차만
   * </ul>
   *
   * <p>두 시각은 {@code Meeting.excuseClosedMeetingAtOrBefore(now)} 로 계산해 넘긴다. 응답 상태 PENDING / EXPIRED 를
   * 이 조합으로 거른다.
   */
  @Query(
      """
      select r from ExcuseRequest r
      join fetch r.attendance a
      join fetch a.user
      join fetch a.meeting m
      where m.group.id = :groupId
        and (:status is null or r.status = :status)
        and (cast(:openAfter as Instant) is null or m.meetingAt > :openAfter)
        and (cast(:closedAtOrBefore as Instant) is null or m.meetingAt <= :closedAtOrBefore)
        and (:cursor is null or r.id < :cursor)
      order by r.id desc
      """)
  List<ExcuseRequest> findPageByGroupId(
      @Param("groupId") Long groupId,
      @Param("status") ExcuseRequestStatus status,
      @Param("openAfter") Instant openAfter,
      @Param("closedAtOrBefore") Instant closedAtOrBefore,
      @Param("cursor") Long cursor,
      Limit limit);
}
