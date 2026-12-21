package com.ontime.meeting.repository;

import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.MeetingAttendanceResponse;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AttendanceRepository extends JpaRepository<Attendance, Long> {

  /** 회차의 멤버별 참석 상태를 등록 순으로. 사용자 정보까지 한 쿼리로 읽어 N+1이 없다. */
  @Query(
      """
      select new com.ontime.meeting.dto.MeetingAttendanceResponse(
          u.id, u.nickname, u.profileImageUrl, a.status, a.departedAt, a.arrivedAt, a.version)
      from Attendance a join a.user u
      where a.meeting.id = :meetingId
      order by a.id asc
      """)
  List<MeetingAttendanceResponse> findResponsesByMeetingId(@Param("meetingId") Long meetingId);

  /** 회차에서 사용자의 참석 행. 응답에 사용자 정보가 필요하므로 같이 읽는다. */
  @Query(
      """
      select a from Attendance a join fetch a.user
      where a.meeting.id = :meetingId and a.user.id = :userId
      """)
  Optional<Attendance> findWithUserByMeetingIdAndUserId(
      @Param("meetingId") Long meetingId, @Param("userId") Long userId);

  /**
   * 그룹을 나간 사용자의, 아직 시작하지 않은 회차의 참석 행을 지운다. 시작한 회차의 기록은 남는다.
   *
   * <p>"시작 전" 조건은 {@link MeetingRepository#findUpcoming} 과 반드시 같아야 한다.
   */
  @Modifying
  @Query(
      """
      delete from Attendance a
      where a.user.id = :userId
        and a.meeting.id in (
          select m.id from Meeting m
          where m.group.id = :groupId
            and m.status = :status
            and m.meetingAt > :now)
      """)
  int deleteUpcoming(
      @Param("groupId") Long groupId,
      @Param("userId") Long userId,
      @Param("status") MeetingStatus status,
      @Param("now") Instant now);

  /** 회차의 참석 행 중 상태가 {@code statuses} 에 든 행. 지각/결석 스케줄러가 아직 끝나지 않은 행을 읽을 때 쓴다. */
  @Query(
      """
      select a from Attendance a
      where a.meeting.id = :meetingId
        and a.status in :statuses
      order by a.id asc
      """)
  List<Attendance> findByMeetingIdAndStatusIn(
      @Param("meetingId") Long meetingId,
      @Param("statuses") Collection<AttendanceStatus> statuses);
}
