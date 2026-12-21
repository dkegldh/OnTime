package com.ontime.meeting.service;

import com.ontime.global.common.CursorResponse;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.service.GroupMembershipReader;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.ArriveRequest;
import com.ontime.meeting.dto.AttendanceResponse;
import com.ontime.meeting.dto.MeetingAttendanceResponse;
import com.ontime.meeting.dto.MeetingDetailResponse;
import com.ontime.meeting.dto.MeetingSummary;
import com.ontime.meeting.dto.NextMeeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.user.domain.User;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회차와 참석.
 *
 * <p>회차/참석 행 생성과 정리는 group 서비스(그룹 생성, 참여, 나가기)가 자기 트랜잭션 안에서 호출한다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MeetingService {

  private final MeetingRepository meetingRepository;
  private final AttendanceRepository attendanceRepository;
  private final GroupMembershipReader groupMembershipReader;
  private final MeetingEventPublisher meetingEventPublisher;
  private final Clock clock;

  /** 일회성 그룹의 회차를 만들고 방장을 READY로 등록한다. */
  @Transactional
  public void createOneTimeMeeting(MeetingGroup group, User owner) {
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
  }

  /**
   * 정기 모임의 회차를 기간 안의 고른 요일마다 만들고, 방장을 모든 회차에 READY로 등록한다. 서버 시각과 같거나 앞선 회차는
   * 만들지 않는다.
   */
  @Transactional
  public void createRecurringMeetings(MeetingGroup group, User owner, Instant now) {
    List<Meeting> meetings =
        group.recurringMeetingTimesAfter(now).stream()
            .map(meetingAt -> Meeting.recurringOf(group, meetingAt))
            .toList();
    meetingRepository.saveAll(meetings);
    attendanceRepository.saveAll(
        meetings.stream().map(meeting -> Attendance.ready(meeting, owner)).toList());
  }

  /** 새로 참여한 멤버를 그룹의 아직 시작하지 않은 회차에 READY로 등록한다. */
  @Transactional
  public void addToUpcomingMeetings(MeetingGroup group, User user, Instant now) {
    List<Attendance> attendances =
        meetingRepository.findUpcoming(group.getId(), MeetingStatus.SCHEDULED, now).stream()
            .map(meeting -> Attendance.ready(meeting, user))
            .toList();
    attendanceRepository.saveAll(attendances);
  }

  /**
   * 그룹을 나간 멤버의, 아직 시작하지 않은 회차의 참석 행을 지운다.
   *
   * <p>남겨 두면 나간 멤버가 상세에 READY로 보이고, 이후 지각 스케줄러가 벌금을 매긴다. 이미 시작한 회차의 기록은 남긴다.
   */
  @Transactional
  public void removeFromUpcomingMeetings(Long groupId, Long userId, Instant now) {
    attendanceRepository.deleteUpcoming(groupId, userId, MeetingStatus.SCHEDULED, now);
  }

  /**
   * 그룹의 바뀐 장소·규칙을 시작 전 회차(SCHEDULED 이고 약속 일시가 {@code now} 보다 뒤)의 스냅샷에 복사한다. 이미 시작한 회차
   * (진행 중, CLOSED)는 바꾸지 않는다. group 서비스가 그룹 규칙을 바꾼 트랜잭션 안에서 호출한다.
   *
   * <p>스케줄러의 회차 시작과 동시에 일어나도 커밋된 {@code status} 로 다시 확인한다({@link
   * MeetingRepository#updateUpcomingRules}).
   *
   * @return 바꾼 회차 수
   */
  @Transactional
  public int applyRulesToUpcomingMeetings(MeetingGroup group, Instant now) {
    Place place = group.getPlace();
    ArrivalRule arrivalRule = group.getArrivalRule();
    FineRule fineRule = group.getFineRule();
    return meetingRepository.updateUpcomingRules(
        group.getId(),
        MeetingStatus.SCHEDULED,
        now,
        place.getName(),
        place.getLatitude(),
        place.getLongitude(),
        arrivalRule.getGraceMinutes(),
        arrivalRule.getAbsentAfterMinutes(),
        arrivalRule.getArrivalRadiusM(),
        fineRule.getFineType(),
        fineRule.getFineAmount(),
        fineRule.getPenaltyText());
  }

  /**
   * 그룹에 진행 중인 회차(시작했고 아직 CLOSED가 아닌 회차)가 있는지. 그룹 삭제가 확정 전 벌금을 피하는 데 쓰이지 않도록 group
   * 서비스가 삭제 전에 호출한다.
   */
  public boolean hasMeetingInProgress(Long groupId, Instant now) {
    return meetingRepository.existsInProgress(
        groupId, MeetingStatus.ONGOING, MeetingStatus.SCHEDULED, now);
  }

  /**
   * 그룹마다 다음 회차(시작 전 회차 중 약속 일시가 가장 이른 회차)를 그룹 id 로 찾는다. 시작 전 회차가 없는 그룹은 결과에 없다.
   * group 서비스가 그룹 목록 한 페이지의 그룹을 한 번에 넘긴다.
   *
   * <p>약속 일시가 같은 회차가 여럿이면 id 가 작은(먼저 만든) 회차다. 이 선택은 쿼리가 한다({@link
   * MeetingRepository#findNextByGroupIds}).
   */
  public Map<Long, NextMeeting> findNextMeetings(Collection<Long> groupIds, Instant now) {
    if (groupIds.isEmpty()) {
      return Map.of();
    }
    return meetingRepository.findNextByGroupIds(groupIds, MeetingStatus.SCHEDULED, now).stream()
        .collect(Collectors.toMap(NextMeeting::groupId, Function.identity()));
  }

  /**
   * 그룹의 규칙·멤버가 바뀌었거나 그룹이 삭제됐음을 실시간 연결에 알린다. 그 그룹 회차의 연결은 상세를 다시 받는다({@code
   * resync}). group 서비스가 바꾼 트랜잭션 안에서 호출하고, 커밋된 뒤에만 나간다.
   */
  public void notifyGroupChanged(Long groupId) {
    meetingEventPublisher.groupChanged(groupId);
  }

  /** 회차 멤버 검사 후 회차의 그룹 id. 검사와 에러는 {@link #get} 과 같다. 실시간 연결 토큰 발급·연결이 쓴다. */
  public Long getGroupIdForMember(Long userId, Long meetingId) {
    return getMeetingForMember(userId, meetingId).getGroup().getId();
  }

  /** 그룹의 회차 목록. 그룹이 없거나 삭제됐으면 {@code GROUP_NOT_FOUND}, 멤버가 아니면 {@code NOT_GROUP_MEMBER}. */
  public CursorResponse<MeetingSummary> list(Long userId, Long groupId, Long cursor, int size) {
    groupMembershipReader.getMembership(userId, groupId);
    List<MeetingSummary> fetched =
        meetingRepository.findPageByGroupId(groupId, userId, cursor, Limit.of(size + 1));
    return CursorResponse.of(fetched, size, MeetingSummary::id);
  }

  /**
   * 회차 상세와 멤버별 상태.
   *
   * <p>없는 회차와 삭제된 그룹의 회차는 {@code MEETING_NOT_FOUND}, 그룹 멤버가 아니면 {@code NOT_GROUP_MEMBER}.
   */
  public MeetingDetailResponse get(Long userId, Long meetingId) {
    Meeting meeting = getMeetingForMember(userId, meetingId);
    List<MeetingAttendanceResponse> attendances =
        attendanceRepository.findResponsesByMeetingId(meetingId);
    return MeetingDetailResponse.of(meeting, userId, attendances);
  }

  /**
   * 출발: 요청자의 참석 상태를 {@code READY → MOVING} 으로 바꾸고 서버 시각을 출발 시각으로 기록한다.
   *
   * <p>회차/멤버 검사는 {@link #get} 과 같다. 이 회차에 참석 행이 없거나(시작 뒤 참여) 전이 규칙에 맞지 않으면 {@code
   * INVALID_STATE}, 약속 3시간 전보다 이르면 {@code MEETING_NOT_OPEN}. 같은 행을 동시에 바꾸면 {@code @Version} 충돌로
   * 나중 커밋이 실패한다.
   */
  @Transactional
  public AttendanceResponse depart(Long userId, Long meetingId) {
    Attendance attendance = getMyAttendance(userId, meetingId);
    attendance.depart(Instant.now(clock));
    return changed(attendance);
  }

  /**
   * 도착: 요청 위치가 약속 장소 반경 안이면 요청자의 참석 상태를 {@code ARRIVED} 또는 {@code LATE_ARRIVED} 로 바꾸고 서버
   * 시각을 도착 시각으로 기록한다. 지각 여부는 서버 시각으로 판정한다.
   *
   * <p>회차/멤버/참석 행 검사는 {@link #depart} 와 같다. 전이와 시간·반경 검사는 {@link Attendance#arrive} 가 한다.
   */
  @Transactional
  public AttendanceResponse arrive(Long userId, Long meetingId, ArriveRequest request) {
    Attendance attendance = getMyAttendance(userId, meetingId);
    attendance.arrive(Instant.now(clock), request.latitude(), request.longitude());
    return changed(attendance);
  }

  /**
   * 바꾼 참석 행을 실시간 연결에 알린다(커밋된 뒤에 나감). flush 하지 않는다: UPDATE 는 커밋 때 나가야 행 잠금을 늦게 잡아,
   * 스케줄러와 같은 행을 바꿀 때 먼저 커밋한 쪽이 이기는 낙관적 락 동작이 그대로다.
   */
  private AttendanceResponse changed(Attendance attendance) {
    meetingEventPublisher.attendanceChanged(attendance);
    return AttendanceResponse.from(attendance);
  }

  /** 회차 멤버 검사 후 요청자의 참석 행. 참석 행이 없으면(시작 뒤 참여) {@code INVALID_STATE}. */
  private Attendance getMyAttendance(Long userId, Long meetingId) {
    getMeetingForMember(userId, meetingId);
    return attendanceRepository
        .findWithUserByMeetingIdAndUserId(meetingId, userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_STATE));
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
}
