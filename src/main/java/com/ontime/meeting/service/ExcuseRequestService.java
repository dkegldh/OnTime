package com.ontime.meeting.service;

import com.ontime.global.common.CursorResponse;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.service.GroupMembershipReader;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.ExcuseRequest;
import com.ontime.meeting.domain.ExcuseRequestState;
import com.ontime.meeting.domain.ExcuseRequestStatus;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.dto.ExcuseRequestResponse;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.ExcuseRequestRepository;
import com.ontime.meeting.repository.MeetingRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 미리 빠지기 신청, 취소, 승인, 거절, 목록.
 *
 * <p>신청·취소는 신청자 본인이, 승인·거절은 방장이 한다(방장은 자기 신청도 승인할 수 있다). 모두 빠지기 마감(약속 24시간 전) 정각
 * 전까지만 할 수 있다. 마감까지 처리되지 않은 신청은 저장 상태 PENDING 그대로 두고, 응답에서 EXPIRED 로 보여준다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ExcuseRequestService {

  private final ExcuseRequestRepository excuseRequestRepository;
  private final MeetingRepository meetingRepository;
  private final AttendanceRepository attendanceRepository;
  private final GroupMembershipReader groupMembershipReader;
  private final MeetingEventPublisher meetingEventPublisher;
  private final Clock clock;

  /**
   * 요청자가 회차에 빠지기를 신청한다.
   *
   * <p>없는 회차와 삭제된 그룹의 회차는 {@code MEETING_NOT_FOUND}, 그룹 멤버가 아니면 {@code NOT_GROUP_MEMBER}, 참석 행이
   * 없거나(시작 뒤 참여) READY가 아니면 {@code INVALID_STATE}, 마감이 지났으면 {@code EXCUSE_DEADLINE_PASSED}, 이미
   * PENDING 신청이 있으면 {@code EXCUSE_ALREADY_REQUESTED}.
   *
   * <p>같은 참석 행의 신청이 동시에 와서 둘 다 "PENDING 없음"을 보더라도 부분 유니크 인덱스가 나중 저장을 막고, 그 위반도
   * {@code EXCUSE_ALREADY_REQUESTED} 로 응답한다. 검사 뒤 그룹 나가기가 먼저 커밋돼 참석 행이 지워지면 FK 위반이 나고, 이는
   * {@code NOT_GROUP_MEMBER} 로 응답한다.
   */
  @Transactional
  public ExcuseRequestResponse request(Long userId, Long meetingId, String reason) {
    getMeetingForMember(userId, meetingId);
    Attendance attendance =
        attendanceRepository
            .findWithUserByMeetingIdAndUserId(meetingId, userId)
            .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_STATE));
    Instant now = Instant.now(clock);
    ExcuseRequest request = ExcuseRequest.request(attendance, reason, now);
    if (excuseRequestRepository.existsPendingByAttendanceId(attendance.getId())) {
      throw new BusinessException(ErrorCode.EXCUSE_ALREADY_REQUESTED);
    }
    try {
      // 제약 위반을 여기서 잡으려고 커밋 전에 flush 한다.
      excuseRequestRepository.saveAndFlush(request);
    } catch (DataIntegrityViolationException e) {
      if (violates(e, ExcuseRequest.UNIQUE_PENDING_PER_ATTENDANCE)) {
        throw new BusinessException(ErrorCode.EXCUSE_ALREADY_REQUESTED);
      }
      if (violates(e, ExcuseRequest.FK_ATTENDANCE)) {
        throw new BusinessException(ErrorCode.NOT_GROUP_MEMBER);
      }
      throw e;
    }
    return ExcuseRequestResponse.of(request, now);
  }

  /**
   * 요청자의 PENDING 신청을 취소한다({@code CANCELED}).
   *
   * <p>회차/멤버 검사는 {@link #request} 와 같다. PENDING 신청이 없으면 {@code EXCUSE_REQUEST_NOT_FOUND}, 마감이
   * 지났으면 {@code EXCUSE_DEADLINE_PASSED}.
   */
  @Transactional
  public void cancel(Long userId, Long meetingId) {
    getMeetingForMember(userId, meetingId);
    ExcuseRequest request =
        excuseRequestRepository
            .findPendingByMeetingIdAndUserId(meetingId, userId)
            .orElseThrow(() -> new BusinessException(ErrorCode.EXCUSE_REQUEST_NOT_FOUND));
    request.cancel(Instant.now(clock));
  }

  /**
   * 방장이 신청을 승인한다. 신청 {@code PENDING → APPROVED} 와 참석 행 {@code READY → EXCUSED} 를 같은 트랜잭션에서 바꾼다.
   *
   * <p>검사 순서: 없는 신청이나 삭제된 그룹의 신청은 {@code EXCUSE_REQUEST_NOT_FOUND} → 그룹 멤버가 아니면 {@code
   * NOT_GROUP_MEMBER} → 방장이 아니면 {@code OWNER_ONLY} → PENDING이 아니면 {@code INVALID_STATE} → 마감이 지났으면
   * {@code EXCUSE_DEADLINE_PASSED}. 취소·거절과 동시에 커밋되면 {@code @Version} 충돌로 나중 쪽이 실패한다.
   */
  @Transactional
  public ExcuseRequestResponse approve(Long userId, Long requestId) {
    ExcuseRequest request = getRequestForOwner(userId, requestId);
    Instant now = Instant.now(clock);
    request.approve(now);
    meetingEventPublisher.attendanceChanged(request.getAttendance());
    return ExcuseRequestResponse.of(request, now);
  }

  /** 방장이 신청을 거절한다({@code REJECTED}). 참석 행은 READY 그대로다. 검사는 {@link #approve} 와 같다. */
  @Transactional
  public ExcuseRequestResponse reject(Long userId, Long requestId) {
    ExcuseRequest request = getRequestForOwner(userId, requestId);
    Instant now = Instant.now(clock);
    request.reject(now);
    return ExcuseRequestResponse.of(request, now);
  }

  /**
   * 그룹의 빠지기 신청 목록(id 내림차순). 그룹 멤버면 누구나 모든 신청을 본다.
   *
   * <p>{@code state} 가 있으면 응답 상태로 거른다. PENDING은 마감 전인 PENDING만, EXPIRED는 마감이 지난 PENDING만이다.
   * 그룹이 없거나 삭제됐으면 {@code GROUP_NOT_FOUND}, 멤버가 아니면 {@code NOT_GROUP_MEMBER}.
   */
  public CursorResponse<ExcuseRequestResponse> list(
      Long userId, Long groupId, ExcuseRequestState state, Long cursor, int size) {
    groupMembershipReader.getMembership(userId, groupId);
    Instant now = Instant.now(clock);
    Instant closedAtOrBefore = Meeting.excuseClosedMeetingAtOrBefore(now);
    List<ExcuseRequest> fetched =
        excuseRequestRepository.findPageByGroupId(
            groupId,
            storedStatusOf(state),
            state == ExcuseRequestState.PENDING ? closedAtOrBefore : null,
            state == ExcuseRequestState.EXPIRED ? closedAtOrBefore : null,
            cursor,
            Limit.of(size + 1));
    List<ExcuseRequestResponse> items =
        fetched.stream().map(request -> ExcuseRequestResponse.of(request, now)).toList();
    return CursorResponse.of(items, size, ExcuseRequestResponse::id);
  }

  /** 응답 상태를 저장 상태 조건으로 바꾼다. EXPIRED는 저장 상태로는 PENDING이다. */
  private static ExcuseRequestStatus storedStatusOf(ExcuseRequestState state) {
    if (state == null) {
      return null;
    }
    return switch (state) {
      case PENDING, EXPIRED -> ExcuseRequestStatus.PENDING;
      case APPROVED -> ExcuseRequestStatus.APPROVED;
      case REJECTED -> ExcuseRequestStatus.REJECTED;
      case CANCELED -> ExcuseRequestStatus.CANCELED;
    };
  }

  private ExcuseRequest getRequestForOwner(Long userId, Long requestId) {
    ExcuseRequest request =
        excuseRequestRepository
            .findWithDetailsById(requestId)
            .filter(r -> r.getAttendance().getMeeting().getGroup().getDeletedAt() == null)
            .orElseThrow(() -> new BusinessException(ErrorCode.EXCUSE_REQUEST_NOT_FOUND));
    GroupMember membership =
        groupMembershipReader.getMembership(
            userId, request.getAttendance().getMeeting().getGroup().getId());
    membership.validateOwner();
    return request;
  }

  /** 없는 회차와 삭제된 그룹의 회차는 {@code MEETING_NOT_FOUND}, 그룹 멤버가 아니면 {@code NOT_GROUP_MEMBER}. */
  private Meeting getMeetingForMember(Long userId, Long meetingId) {
    Meeting meeting =
        meetingRepository
            .findWithGroupById(meetingId)
            .filter(m -> m.getGroup().getDeletedAt() == null)
            .orElseThrow(() -> new BusinessException(ErrorCode.MEETING_NOT_FOUND));
    groupMembershipReader.getMembership(userId, meeting.getGroup().getId());
    return meeting;
  }

  /** 이 예외가 {@code constraintName} 제약 위반 때문인지 본다. */
  private static boolean violates(DataIntegrityViolationException e, String constraintName) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof ConstraintViolationException cve
          && constraintName.equalsIgnoreCase(cve.getConstraintName())) {
        return true;
      }
    }
    return false;
  }
}
