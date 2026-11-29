package com.ontime.meeting.service;

import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 지각/결석 처리. 스케줄러가 처리할 회차를 찾고, 회차마다 {@link #process} 를 따로 호출해 회차 단위 트랜잭션으로 처리한다.
 *
 * <p>여러 인스턴스가 동시에 같은 회차를 처리해도 결과가 같다. 회차 행을 비관적 락으로 읽어 같은 회차의 처리는 한 번에 하나씩
 * 진행되고, 나중에 들어온 쪽은 앞선 처리가 커밋한 상태를 보고 판단한다. 도착 버튼과 같은 참석 행을 동시에 바꾸면 {@code @Version}
 * 충돌로 나중 커밋의 회차 트랜잭션 전체가 롤백되고, 그 회차는 다음 실행에서 다시 처리된다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AttendanceDeadlineService {

  /** 스케줄러가 처리하는 회차 상태. CLOSED는 끝난 회차라 보지 않는다. */
  private static final Set<MeetingStatus> OPEN_MEETING_STATUSES =
      EnumSet.of(MeetingStatus.SCHEDULED, MeetingStatus.ONGOING);

  /** 스케줄러가 바꿀 수 있는(아직 결과가 확정되지 않은) 참석 상태. */
  private static final Set<AttendanceStatus> PENDING_ATTENDANCE_STATUSES =
      EnumSet.of(AttendanceStatus.READY, AttendanceStatus.MOVING, AttendanceStatus.LATE);

  private final MeetingRepository meetingRepository;
  private final AttendanceRepository attendanceRepository;

  /** 서버 시각 {@code now} 에 처리할 회차 id: SCHEDULED/ONGOING이고 약속 시각 정각이 지난 회차 (삭제된 그룹 제외). */
  public List<Long> findMeetingIdsToProcess(Instant now) {
    return meetingRepository.findIdsToProcess(OPEN_MEETING_STATUSES, now);
  }

  /**
   * 한 회차를 서버 시각 {@code now} 기준으로 처리한다. 이 메서드 하나가 회차 하나의 트랜잭션이다.
   *
   * <ol>
   *   <li>SCHEDULED면 ONGOING으로 바꾼다. (약속 시각 정각부터)
   *   <li>READY/MOVING/LATE 행을 진행시킨다: 유예 끝 정각부터 LATE, 결석 시각 정각부터 ABSENT.
   *   <li>결석 시각 정각부터는 남은 행이 모두 ABSENT가 됐으므로 회차를 CLOSED로 바꾼다.
   * </ol>
   *
   * <p>없는 회차, 이미 CLOSED인 회차(다른 인스턴스가 먼저 처리), 대상을 고른 뒤 그룹이 삭제된 회차, 아직 시작하지 않은 회차는
   * 아무것도 바꾸지 않는다.
   */
  @Transactional
  public void process(Long meetingId, Instant now) {
    Meeting meeting = meetingRepository.findByIdForUpdate(meetingId).orElse(null);
    if (meeting == null
        || meeting.getStatus() == MeetingStatus.CLOSED
        || meeting.getGroup().getDeletedAt() != null
        || !meeting.hasStartedAt(now)) {
      return;
    }
    if (meeting.getStatus() == MeetingStatus.SCHEDULED) {
      meeting.start(now);
    }
    List<Attendance> pending =
        attendanceRepository.findByMeetingIdAndStatusIn(meetingId, PENDING_ATTENDANCE_STATUSES);
    pending.forEach(attendance -> attendance.applyDeadlines(now));
    if (meeting.isAbsentAt(now)) {
      meeting.close(now);
    }
  }
}
