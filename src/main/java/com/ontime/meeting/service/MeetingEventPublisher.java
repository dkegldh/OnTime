package com.ontime.meeting.service;

import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 회차 상태 변경을 트랜잭션 안에서 알린다. 실제 전달은 커밋된 뒤 {@link MeetingEventRelay} 가 한다. 롤백되면 아무것도 나가지
 * 않는다.
 *
 * <p>엔티티를 그대로 넘긴다. 버전은 커밋(flush) 때 오르므로, 커밋 뒤에 값을 읽어야 커밋된 버전을 보낸다.
 */
@Component
@RequiredArgsConstructor
public class MeetingEventPublisher {

  private final ApplicationEventPublisher applicationEventPublisher;

  /** 참석 행의 상태가 바뀜. */
  public void attendanceChanged(Attendance attendance) {
    applicationEventPublisher.publishEvent(new AttendanceChanged(attendance));
  }

  /** 회차 상태가 바뀜(시작, 종료). */
  public void meetingStatusChanged(Meeting meeting) {
    applicationEventPublisher.publishEvent(new MeetingStatusChanged(meeting));
  }

  /** 그룹 규칙·멤버가 바뀌었거나 그룹이 삭제됨. 그 그룹 회차의 연결은 상세를 다시 받아야 한다. */
  public void groupChanged(Long groupId) {
    applicationEventPublisher.publishEvent(new GroupChanged(groupId));
  }

  record AttendanceChanged(Attendance attendance) {}

  record MeetingStatusChanged(Meeting meeting) {}

  record GroupChanged(Long groupId) {}
}
