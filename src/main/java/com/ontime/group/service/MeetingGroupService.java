package com.ontime.group.service;

import com.ontime.global.common.CursorResponse;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.dto.CreateMeetingGroupRequest;
import com.ontime.group.dto.MeetingGroupListRow;
import com.ontime.group.dto.MeetingGroupResponse;
import com.ontime.group.dto.MeetingGroupSummary;
import com.ontime.group.dto.UpdateMeetingGroupRequest;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.dto.NextMeeting;
import com.ontime.meeting.service.MeetingService;
import com.ontime.user.domain.User;
import com.ontime.user.service.UserService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MeetingGroupService {

  private final MeetingGroupRepository meetingGroupRepository;
  private final GroupMemberRepository groupMemberRepository;
  private final GroupMembershipReader groupMembershipReader;
  private final UserService userService;
  private final MeetingService meetingService;
  private final Clock clock;

  /**
   * 그룹을 만들고, 만든 사람을 방장으로 등록한다. 같은 트랜잭션에서 회차와 방장의 참석 행도 만든다.
   *
   * <p>일회성 약속은 회차 1개, 정기 모임은 기간 안의 고른 요일마다 서버 시각 뒤에 열리는 회차 전부를 만든다.
   */
  @Transactional
  public MeetingGroupResponse create(Long userId, CreateMeetingGroupRequest request) {
    Instant now = Instant.now(clock);
    MeetingGroup group =
        switch (request.groupType()) {
          case ONE_TIME ->
              MeetingGroup.createOneTime(
                  request.name(),
                  request.toPlace(),
                  request.startDate(),
                  request.meetingTime(),
                  request.toArrivalRule(),
                  request.toFineRule(),
                  now);
          case RECURRING ->
              MeetingGroup.createRecurring(
                  request.name(),
                  request.toPlace(),
                  request.startDate(),
                  request.endDate(),
                  request.toWeekdays(),
                  request.meetingTime(),
                  request.toArrivalRule(),
                  request.toFineRule(),
                  now);
        };
    meetingGroupRepository.save(group);
    User user = userService.getReference(userId);
    GroupMember owner = groupMemberRepository.save(GroupMember.owner(group, user));
    switch (group.getType()) {
      case ONE_TIME -> meetingService.createOneTimeMeeting(group, user);
      case RECURRING -> meetingService.createRecurringMeetings(group, user, now);
    }
    return MeetingGroupResponse.of(owner);
  }

  /**
   * 내가 속한 그룹 목록. 항목마다 다음 회차(시작 전 회차 중 가장 이른 회차)를 붙인다.
   *
   * <p>다음 회차는 페이지의 그룹 전부를 한 쿼리로 읽는다(그룹마다 쿼리하지 않음). "시작 전"은 요청의 서버 시각 하나로 판정한다.
   */
  public CursorResponse<MeetingGroupSummary> list(Long userId, Long cursor, int size) {
    Instant now = Instant.now(clock);
    CursorResponse<MeetingGroupListRow> page =
        CursorResponse.of(
            groupMemberRepository.findPageByUserId(userId, cursor, Limit.of(size + 1)),
            size,
            MeetingGroupListRow::id);
    Map<Long, NextMeeting> nextMeetings =
        meetingService.findNextMeetings(
            page.items().stream().map(MeetingGroupListRow::id).toList(), now);
    List<MeetingGroupSummary> items =
        page.items().stream()
            .map(row -> MeetingGroupSummary.of(row, nextMeetings.get(row.id())))
            .toList();
    return new CursorResponse<>(items, page.nextCursor(), page.hasNext());
  }

  public MeetingGroupResponse get(Long userId, Long groupId) {
    return MeetingGroupResponse.of(groupMembershipReader.getMembership(userId, groupId));
  }

  /**
   * 그룹 이름, 장소, 지각/결석 규칙, 벌금 규칙 중 보낸 값만 바꾼다. 방장만 할 수 있다.
   *
   * <p>규칙은 현재 값과 합친 바뀐 뒤의 전체 규칙으로 검사한다(결석 판정 시간 &gt; 유예시간, 벌금 종류별 필수값). 어긋나면 {@code
   * VALIDATION_FAILED} 이고 아무것도 바꾸지 않는다.
   *
   * <p>규칙을 바꾸면 같은 트랜잭션에서 시작 전 회차(약속 시각이 요청의 서버 시각보다 뒤인 SCHEDULED)의 스냅샷에만 복사한다. 이미
   * 시작한 회차(진행 중, CLOSED)는 지각 판정과 부과 금액이 바뀌지 않도록 그대로 둔다. 이름만 바꾸면 회차를 건드리지 않는다.
   *
   * <p>같은 그룹의 다른 수정·삭제와 동시에 커밋되면 그룹 {@code @Version} 으로 나중 쪽이 실패하고({@code
   * CONCURRENT_UPDATE}), 회차 스냅샷 변경도 같이 롤백된다.
   */
  @Transactional
  public MeetingGroupResponse update(Long userId, Long groupId, UpdateMeetingGroupRequest request) {
    Instant now = Instant.now(clock);
    GroupMember membership = groupMembershipReader.getMembership(userId, groupId);
    membership.validateOwner();
    MeetingGroup group = membership.getGroup();
    if (request.changesRules()) {
      // 세 값을 모두 만든(검사한) 뒤에 바꾼다.
      group.changeRules(
          request.toPlace(group.getPlace()),
          request.toArrivalRule(group.getArrivalRule()),
          request.toFineRule(group.getFineRule()));
      meetingService.applyRulesToUpcomingMeetings(group, now);
    }
    if (request.name() != null) {
      group.rename(request.name());
    }
    // 이름만 바꿔도 회차 상세의 groupName 이 바뀌므로 알린다.
    meetingService.notifyGroupChanged(groupId);
    return MeetingGroupResponse.of(membership);
  }

  /**
   * 그룹을 soft delete 한다. 방장만 할 수 있다.
   *
   * <p>진행 중인 회차(시작했고 아직 CLOSED가 아닌 회차)가 있으면 {@code GROUP_HAS_ONGOING_MEETING}. 삭제된 그룹의 회차는
   * 스케줄러가 처리하지 않으므로, 약속 도중에 지우면 확정 전 결석 벌금을 피할 수 있기 때문이다. 회차는 결석 시각 정각 뒤 스케줄러가
   * 벌금을 부과하고 CLOSED로 바꾼 뒤에 삭제할 수 있다.
   *
   * <p>판정은 요청의 서버 시각 하나로 한다. 약속 시각 전에 판정해 허용된 삭제는 시작 전 취소로 보고, 커밋까지 사이에 약속 시각이
   * 지나도 거절하지 않는다. {@code deleted_at} UPDATE 는 커밋 때 나가므로 그룹 행 잠금(면제·납부의 {@code FOR NO KEY
   * UPDATE})을 기다리는 동안 이 사이가 길어질 수 있다. 그 사이 스케줄러가 시작 처리한 회차는 삭제 커밋 뒤 ONGOING 으로 남고 더는
   * 처리되지 않는다(시작 전 취소와 같은 결과).
   */
  @Transactional
  public void delete(Long userId, Long groupId) {
    Instant now = Instant.now(clock);
    GroupMember membership = groupMembershipReader.getMembership(userId, groupId);
    membership.validateOwner();
    if (meetingService.hasMeetingInProgress(groupId, now)) {
      throw new BusinessException(ErrorCode.GROUP_HAS_ONGOING_MEETING);
    }
    membership.getGroup().delete(now);
    meetingService.notifyGroupChanged(groupId);
  }
}
