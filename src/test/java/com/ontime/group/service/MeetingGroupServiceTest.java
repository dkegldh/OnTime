package com.ontime.group.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.AdditionalAnswers.returnsFirstArg;

import com.ontime.global.common.CursorResponse;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.FineType;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.GroupRole;
import com.ontime.group.domain.GroupType;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.domain.Weekday;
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
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Limit;

@ExtendWith(MockitoExtension.class)
class MeetingGroupServiceTest {

  // 서버 시각 2026-11-25 12:00 KST
  private static final Instant NOW = Instant.parse("2026-11-25T03:00:00Z");
  private static final Long USER_ID = 10L;
  private static final Long GROUP_ID = 1L;

  @Mock private MeetingGroupRepository meetingGroupRepository;
  @Mock private GroupMemberRepository groupMemberRepository;
  @Mock private UserService userService;
  @Mock private MeetingService meetingService;

  private MeetingGroupService service;

  @BeforeEach
  void setUp() {
    service =
        new MeetingGroupService(
            meetingGroupRepository,
            groupMemberRepository,
            new GroupMembershipReader(meetingGroupRepository, groupMemberRepository),
            userService,
            meetingService,
            Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private static CreateMeetingGroupRequest request(LocalDate date, LocalTime time) {
    return new CreateMeetingGroupRequest(
        null, "금요일 모임", "강남역", 37.4979, 127.0276, date, null, null, time, 5, 60, 200,
        FineType.MONEY, 3000L, "무시되는 문구");
  }

  private static MeetingGroup group() {
    return MeetingGroup.createOneTime(
        "금요일 모임",
        Place.of("강남역", 37.4979, 127.0276),
        LocalDate.of(2026, 12, 4),
        LocalTime.of(19, 0),
        ArrivalRule.of(5, 60, 200),
        FineRule.money(3000),
        NOW);
  }

  private void givenOwner(MeetingGroup group) {
    given(meetingGroupRepository.findByIdAndDeletedAtIsNull(GROUP_ID))
        .willReturn(Optional.of(group));
    given(groupMemberRepository.findByGroupIdAndUserId(GROUP_ID, USER_ID))
        .willReturn(Optional.of(GroupMember.owner(group, User.create("방장"))));
  }

  private void givenPlainMember(MeetingGroup group) {
    given(meetingGroupRepository.findByIdAndDeletedAtIsNull(GROUP_ID))
        .willReturn(Optional.of(group));
    given(groupMemberRepository.findByGroupIdAndUserId(GROUP_ID, USER_ID))
        .willReturn(Optional.of(GroupMember.member(group, User.create("멤버"))));
  }

  private void givenNonMember(MeetingGroup group) {
    given(meetingGroupRepository.findByIdAndDeletedAtIsNull(GROUP_ID))
        .willReturn(Optional.of(group));
    given(groupMemberRepository.findByGroupIdAndUserId(GROUP_ID, USER_ID))
        .willReturn(Optional.empty());
  }

  @Test
  @DisplayName("그룹을 만들면 요청자가 방장으로 등록되고, MONEY 규칙이면 벌칙 문구를 버린다")
  void create_validRequest_registersRequesterAsOwner() {
    // given
    User requester = User.create("방장");
    given(userService.getReference(USER_ID)).willReturn(requester);
    given(groupMemberRepository.save(any(GroupMember.class))).willAnswer(returnsFirstArg());

    // when
    MeetingGroupResponse response =
        service.create(USER_ID, request(LocalDate.of(2026, 12, 4), LocalTime.of(19, 0)));

    // then
    ArgumentCaptor<GroupMember> captor = ArgumentCaptor.forClass(GroupMember.class);
    verify(groupMemberRepository).save(captor.capture());
    GroupMember owner = captor.getValue();
    assertThat(owner.getUser()).isSameAs(requester);
    assertThat(owner.getRole()).isEqualTo(GroupRole.OWNER);
    assertThat(response.myRole()).isEqualTo(GroupRole.OWNER);
    assertThat(response.type()).isEqualTo(GroupType.ONE_TIME);
    assertThat(response.fineAmount()).isEqualTo(3000L);
    assertThat(response.penaltyText()).isNull();
    // 회차와 방장 참석 행은 같은 그룹과 같은 사용자로 만든다
    ArgumentCaptor<MeetingGroup> groupCaptor = ArgumentCaptor.forClass(MeetingGroup.class);
    verify(meetingService).createOneTimeMeeting(groupCaptor.capture(), eq(requester));
    assertThat(groupCaptor.getValue()).isSameAs(owner.getGroup());
    // type을 생략하면 일회성이라 정기 모임 회차는 만들지 않는다
    verify(meetingService, never()).createRecurringMeetings(any(), any(), any());
  }

  @Test
  @DisplayName("정기 모임을 만들면 정기 모임 회차 생성을 서버 시각으로 요청하고, 일회성 회차는 만들지 않는다")
  void create_recurring_createsRecurringMeetingsWithServerTime() {
    // given
    User requester = User.create("방장");
    given(userService.getReference(USER_ID)).willReturn(requester);
    given(groupMemberRepository.save(any(GroupMember.class))).willAnswer(returnsFirstArg());
    CreateMeetingGroupRequest request =
        new CreateMeetingGroupRequest(
            GroupType.RECURRING, "스터디", "강남역", 37.4979, 127.0276, LocalDate.of(2026, 11, 30),
            LocalDate.of(2026, 12, 13), List.of(Weekday.WED, Weekday.MON), LocalTime.of(19, 0), 5,
            60, 200, FineType.MONEY, 3000L, null);

    // when
    MeetingGroupResponse response = service.create(USER_ID, request);

    // then
    assertThat(response.type()).isEqualTo(GroupType.RECURRING);
    assertThat(response.endDate()).isEqualTo(LocalDate.of(2026, 12, 13));
    assertThat(response.daysOfWeek()).containsExactly(Weekday.MON, Weekday.WED);
    ArgumentCaptor<MeetingGroup> groupCaptor = ArgumentCaptor.forClass(MeetingGroup.class);
    verify(meetingService).createRecurringMeetings(groupCaptor.capture(), eq(requester), eq(NOW));
    assertThat(groupCaptor.getValue().getType()).isEqualTo(GroupType.RECURRING);
    verify(meetingService, never()).createOneTimeMeeting(any(), any());
  }

  @Test
  @DisplayName("정기 모임에 만들 회차가 없으면 NO_MEETING_IN_PERIOD로 거절되고 아무것도 저장하지 않는다")
  void create_recurringWithoutMeeting_rejectedAndNothingSaved() {
    // given: 2026-11-30(월) ~ 2026-12-01(화), 금요일만
    CreateMeetingGroupRequest request =
        new CreateMeetingGroupRequest(
            GroupType.RECURRING, "스터디", "강남역", 37.4979, 127.0276, LocalDate.of(2026, 11, 30),
            LocalDate.of(2026, 12, 1), List.of(Weekday.FRI), LocalTime.of(19, 0), 5, 60, 200,
            FineType.MONEY, 3000L, null);

    // when & then
    assertThatThrownBy(() -> service.create(USER_ID, request))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NO_MEETING_IN_PERIOD);
    verify(meetingGroupRepository, never()).save(any());
    verify(groupMemberRepository, never()).save(any());
    verify(meetingService, never()).createRecurringMeetings(any(), any(), any());
  }

  @Test
  @DisplayName("약속 일시가 서버 시각과 같으면 MEETING_TIME_IN_PAST로 거절되고 아무것도 저장하지 않는다")
  void create_meetingAtNow_rejectedAndNothingSaved() {
    // given: NOW = 2026-11-25 12:00 KST
    CreateMeetingGroupRequest request = request(LocalDate.of(2026, 11, 25), LocalTime.of(12, 0));

    // when & then
    assertThatThrownBy(() -> service.create(USER_ID, request))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.MEETING_TIME_IN_PAST);
    verify(meetingGroupRepository, never()).save(any());
    verify(groupMemberRepository, never()).save(any());
    verify(meetingService, never()).createOneTimeMeeting(any(), any());
  }

  @Test
  @DisplayName("목록은 size + 1개를 조회해 다음 페이지가 있으면 마지막 항목 id를 커서로 준다")
  void list_moreThanSize_returnsNextCursorOfLastItem() {
    // given
    given(groupMemberRepository.findPageByUserId(USER_ID, null, Limit.of(3)))
        .willReturn(List.of(row(30L), row(20L), row(10L)));
    given(meetingService.findNextMeetings(List.of(30L, 20L), NOW)).willReturn(Map.of());

    // when
    CursorResponse<MeetingGroupSummary> response = service.list(USER_ID, null, 2);

    // then
    assertThat(response.items()).extracting(MeetingGroupSummary::id).containsExactly(30L, 20L);
    assertThat(response.hasNext()).isTrue();
    assertThat(response.nextCursor()).isEqualTo(20L);
  }

  @Test
  @DisplayName("목록 조회 결과가 size개 이하면 마지막 페이지다")
  void list_exactlySize_isLastPage() {
    // given
    given(groupMemberRepository.findPageByUserId(USER_ID, 50L, Limit.of(3)))
        .willReturn(List.of(row(30L), row(20L)));
    given(meetingService.findNextMeetings(List.of(30L, 20L), NOW)).willReturn(Map.of());

    // when
    CursorResponse<MeetingGroupSummary> response = service.list(USER_ID, 50L, 2);

    // then
    assertThat(response.items()).extracting(MeetingGroupSummary::id).containsExactly(30L, 20L);
    assertThat(response.hasNext()).isFalse();
    assertThat(response.nextCursor()).isNull();
  }

  @Test
  @DisplayName("목록 항목마다 그 그룹의 다음 회차를 붙이고, 다음 회차가 없는 그룹은 null 이다")
  void list_attachesNextMeetingPerGroup_nullWhenNone() {
    // given: 다음 페이지용으로 더 읽은 10번 그룹은 다음 회차 조회에 넘기지 않는다
    Instant nextAt = Instant.parse("2026-12-04T10:00:00Z");
    given(groupMemberRepository.findPageByUserId(USER_ID, null, Limit.of(3)))
        .willReturn(List.of(row(30L), row(20L), row(10L)));
    given(meetingService.findNextMeetings(List.of(30L, 20L), NOW))
        .willReturn(Map.of(20L, new NextMeeting(20L, 200L, nextAt)));

    // when
    CursorResponse<MeetingGroupSummary> response = service.list(USER_ID, null, 2);

    // then
    assertThat(response.items())
        .extracting(
            MeetingGroupSummary::id,
            MeetingGroupSummary::nextMeetingId,
            MeetingGroupSummary::nextMeetingAt)
        .containsExactly(tuple(30L, null, null), tuple(20L, 200L, nextAt));
    assertThat(response.nextCursor()).isEqualTo(20L);
  }

  private static MeetingGroupListRow row(Long id) {
    return new MeetingGroupListRow(
        id, "모임", GroupType.ONE_TIME, "강남역", LocalDate.of(2026, 12, 4), LocalTime.of(19, 0),
        GroupRole.OWNER);
  }

  @Test
  @DisplayName("멤버는 그룹 상세를 볼 수 있다")
  void get_member_returnsDetailWithRole() {
    // given
    givenOwner(group());

    // when
    MeetingGroupResponse response = service.get(USER_ID, GROUP_ID);

    // then
    assertThat(response.name()).isEqualTo("금요일 모임");
    assertThat(response.myRole()).isEqualTo(GroupRole.OWNER);
  }

  @Test
  @DisplayName("없거나 삭제된 그룹을 조회하면 GROUP_NOT_FOUND로 거절된다")
  void get_missingGroup_rejectedWithGroupNotFound() {
    // given
    given(meetingGroupRepository.findByIdAndDeletedAtIsNull(GROUP_ID)).willReturn(Optional.empty());

    // when & then
    assertThatThrownBy(() -> service.get(USER_ID, GROUP_ID))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.GROUP_NOT_FOUND);
  }

  @Test
  @DisplayName("멤버가 아니면 그룹 상세 조회가 NOT_GROUP_MEMBER로 거절된다")
  void get_nonMember_rejectedWithNotGroupMember() {
    // given
    givenNonMember(group());

    // when & then
    assertThatThrownBy(() -> service.get(USER_ID, GROUP_ID))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NOT_GROUP_MEMBER);
  }

  @Test
  @DisplayName("방장이 이름을 바꾸면 그룹 이름이 바뀐다")
  void update_owner_renamesGroup() {
    // given
    MeetingGroup group = group();
    givenOwner(group);

    // when
    MeetingGroupResponse response =
        service.update(USER_ID, GROUP_ID, UpdateMeetingGroupRequest.nameOnly("토요일 모임"));

    // then
    assertThat(group.getName()).isEqualTo("토요일 모임");
    assertThat(response.name()).isEqualTo("토요일 모임");
  }

  @Test
  @DisplayName("멤버가 아니면 이름 수정이 NOT_GROUP_MEMBER로 거절되고 이름이 그대로다")
  void update_nonMember_rejectedAndNameUnchanged() {
    // given
    MeetingGroup group = group();
    givenNonMember(group);
    UpdateMeetingGroupRequest request = UpdateMeetingGroupRequest.nameOnly("토요일 모임");

    // when & then
    assertThatThrownBy(() -> service.update(USER_ID, GROUP_ID, request))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NOT_GROUP_MEMBER);
    assertThat(group.getName()).isEqualTo("금요일 모임");
  }

  @Test
  @DisplayName("일반 멤버가 이름을 바꾸면 OWNER_ONLY로 거절되고 이름이 그대로다")
  void update_plainMember_rejectedWithOwnerOnlyAndNameUnchanged() {
    // given
    MeetingGroup group = group();
    givenPlainMember(group);
    UpdateMeetingGroupRequest request = UpdateMeetingGroupRequest.nameOnly("토요일 모임");

    // when & then
    assertThatThrownBy(() -> service.update(USER_ID, GROUP_ID, request))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.OWNER_ONLY);
    assertThat(group.getName()).isEqualTo("금요일 모임");
  }

  @Test
  @DisplayName("방장이 이름만 바꾸면 회차 스냅샷 반영을 호출하지 않는다")
  void update_nameOnly_doesNotTouchMeetings() {
    // given
    MeetingGroup group = group();
    givenOwner(group);

    // when
    service.update(USER_ID, GROUP_ID, UpdateMeetingGroupRequest.nameOnly("토요일 모임"));

    // then
    assertThat(group.getName()).isEqualTo("토요일 모임");
    assertThat(group.getPlace().getName()).isEqualTo("강남역");
    assertThat(group.getArrivalRule().getGraceMinutes()).isEqualTo(5);
    assertThat(group.getFineRule().getFineAmount()).isEqualTo(3000L);
    verify(meetingService, never()).applyRulesToUpcomingMeetings(any(), any());
  }

  @Test
  @DisplayName("방장이 규칙을 바꾸면 그룹 규칙이 바뀌고, 요청의 서버 시각으로 시작 전 회차에 반영한다")
  void update_ownerChangesRules_changesGroupAndAppliesWithServerTime() {
    // given
    MeetingGroup group = group();
    givenOwner(group);
    UpdateMeetingGroupRequest request =
        new UpdateMeetingGroupRequest(
            "토요일 모임", "역삼역", 37.5006, 127.0364, 10, null, 300, FineType.TEXT, null, "커피 사기");

    // when
    MeetingGroupResponse response = service.update(USER_ID, GROUP_ID, request);

    // then
    assertThat(group.getName()).isEqualTo("토요일 모임");
    assertThat(group.getPlace().getName()).isEqualTo("역삼역");
    assertThat(group.getPlace().getLatitude()).isEqualTo(37.5006);
    assertThat(group.getArrivalRule().getGraceMinutes()).isEqualTo(10);
    assertThat(group.getArrivalRule().getAbsentAfterMinutes()).isEqualTo(60);
    assertThat(group.getArrivalRule().getArrivalRadiusM()).isEqualTo(300);
    assertThat(group.getFineRule().getFineType()).isEqualTo(FineType.TEXT);
    assertThat(group.getFineRule().getFineAmount()).isZero();
    assertThat(response.penaltyText()).isEqualTo("커피 사기");
    assertThat(response.graceMinutes()).isEqualTo(10);
    verify(meetingService).applyRulesToUpcomingMeetings(group, NOW);
  }

  @Test
  @DisplayName("바뀐 뒤의 규칙이 어긋나면 VALIDATION_FAILED로 거절되고 이름과 규칙 모두 그대로이며 회차에 반영하지 않는다")
  void update_mergedRuleInvalid_rejectedAndNothingChanged() {
    // given: 결석 판정 60분인 그룹의 유예를 60분으로
    MeetingGroup group = group();
    givenOwner(group);
    UpdateMeetingGroupRequest request =
        new UpdateMeetingGroupRequest(
            "토요일 모임", "역삼역", 37.5006, 127.0364, 60, null, null, null, null, null);

    // when & then
    assertThatThrownBy(() -> service.update(USER_ID, GROUP_ID, request))
        .isInstanceOf(BusinessException.class)
        .hasMessage("absentAfterLongerThanGrace: 결석 판정 시간은 유예시간보다 길어야 해요.")
        .extracting("errorCode")
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
    assertThat(group.getName()).isEqualTo("금요일 모임");
    assertThat(group.getPlace().getName()).isEqualTo("강남역");
    assertThat(group.getArrivalRule().getGraceMinutes()).isEqualTo(5);
    verify(meetingService, never()).applyRulesToUpcomingMeetings(any(), any());
  }

  @Test
  @DisplayName("일반 멤버가 규칙을 바꾸면 OWNER_ONLY로 거절되고 규칙이 그대로이며 회차에 반영하지 않는다")
  void update_plainMemberChangesRules_rejectedAndUnchanged() {
    // given
    MeetingGroup group = group();
    givenPlainMember(group);
    UpdateMeetingGroupRequest request =
        new UpdateMeetingGroupRequest(null, null, null, null, 10, null, null, null, null, null);

    // when & then
    assertThatThrownBy(() -> service.update(USER_ID, GROUP_ID, request))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.OWNER_ONLY);
    assertThat(group.getArrivalRule().getGraceMinutes()).isEqualTo(5);
    verify(meetingService, never()).applyRulesToUpcomingMeetings(any(), any());
  }

  @Test
  @DisplayName("방장이 삭제하면 서버 시각으로 삭제 시각이 기록된다")
  void delete_owner_recordsServerTimeAsDeletedAt() {
    // given
    MeetingGroup group = group();
    givenOwner(group);

    // when
    service.delete(USER_ID, GROUP_ID);

    // then
    assertThat(group.getDeletedAt()).isEqualTo(NOW);
    verify(meetingService).hasMeetingInProgress(GROUP_ID, NOW);
  }

  @Test
  @DisplayName("진행 중인 회차가 있으면 방장의 삭제도 GROUP_HAS_ONGOING_MEETING으로 거절되고 그룹이 삭제되지 않는다")
  void delete_ownerWithMeetingInProgress_rejectedAndNotDeleted() {
    // given
    MeetingGroup group = group();
    givenOwner(group);
    given(meetingService.hasMeetingInProgress(GROUP_ID, NOW)).willReturn(true);

    // when & then
    assertThatThrownBy(() -> service.delete(USER_ID, GROUP_ID))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.GROUP_HAS_ONGOING_MEETING);
    assertThat(group.getDeletedAt()).isNull();
  }

  @Test
  @DisplayName("멤버가 아니면 삭제가 NOT_GROUP_MEMBER로 거절되고 그룹이 삭제되지 않는다")
  void delete_nonMember_rejectedAndNotDeleted() {
    // given
    MeetingGroup group = group();
    givenNonMember(group);

    // when & then
    assertThatThrownBy(() -> service.delete(USER_ID, GROUP_ID))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NOT_GROUP_MEMBER);
    assertThat(group.getDeletedAt()).isNull();
    verify(meetingService, never()).hasMeetingInProgress(any(), any());
  }

  @Test
  @DisplayName("일반 멤버가 삭제하면 OWNER_ONLY로 거절되고 그룹이 삭제되지 않는다")
  void delete_plainMember_rejectedWithOwnerOnlyAndNotDeleted() {
    // given
    MeetingGroup group = group();
    givenPlainMember(group);

    // when & then
    assertThatThrownBy(() -> service.delete(USER_ID, GROUP_ID))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.OWNER_ONLY);
    assertThat(group.getDeletedAt()).isNull();
    verify(meetingService, never()).hasMeetingInProgress(any(), any());
  }
}
