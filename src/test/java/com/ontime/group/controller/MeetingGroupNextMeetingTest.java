package com.ontime.group.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.domain.Weekday;
import com.ontime.group.domain.Weekdays;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.NextMeeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.meeting.service.AttendanceDeadlineService;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 그룹 목록의 다음 회차(#90)를 실제 DB로 검증한다.
 *
 * <p>"다음 회차" = 시작 전 회차(SCHEDULED 이고 약속 시각이 서버 시각보다 뒤) 중 약속 시각이 가장 이른 회차. 약속 시각 정각부터는
 * 시작한 회차라 다음 회차가 아니다(스케줄러가 아직 ONGOING 으로 바꾸지 않았어도).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class MeetingGroupNextMeetingTest {

  private static final String BASE = "/api/v1/meeting-groups";

  // 정기 모임: 2026-11-30(월) ~ 12-09(수), 월·수 19:00 KST. 회차 4개 (기대값은 손으로 계산한 상수)
  private static final Instant FIRST = Instant.parse("2026-11-30T10:00:00Z");
  private static final Instant SECOND = Instant.parse("2026-12-02T10:00:00Z");
  private static final Instant LAST = Instant.parse("2026-12-09T10:00:00Z");

  // 일회성 약속: 2026-12-04(금) 19:00 KST
  private static final Instant ONE_TIME_AT = Instant.parse("2026-12-04T10:00:00Z");

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private MutableClock clock;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private JdbcTemplate jdbcTemplate;

  private User owner;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    owner = userRepository.save(User.create("방장"));
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  // ---- 준비 ----

  /** 회차 4개(11-30, 12-02, 12-07, 12-09)인 정기 모임. 회차는 늦은 것부터 저장해 id 순서와 약속 시각 순서를 뒤집는다. */
  private RecurringGroup saveRecurringGroup() {
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createRecurring(
                "월수 스터디",
                Place.of("강남역", 37.4979, 127.0276),
                LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 9),
                Weekdays.of(List.of(Weekday.MON, Weekday.WED)),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    List<Instant> times = group.recurringMeetingTimesAfter(MutableClockConfig.NOW);
    assertThat(times).hasSize(4).startsWith(FIRST, SECOND).endsWith(LAST);
    Meeting[] meetings = new Meeting[times.size()];
    for (int i = times.size() - 1; i >= 0; i--) {
      meetings[i] = meetingRepository.save(Meeting.recurringOf(group, times.get(i)));
      attendanceRepository.save(Attendance.ready(meetings[i], owner));
    }
    return new RecurringGroup(group.getId(), List.of(meetings));
  }

  /** 회차는 약속 시각 순서. */
  private record RecurringGroup(Long groupId, List<Meeting> meetings) {}

  /** 회차 하나(12-04 19:00 KST)인 일회성 그룹. */
  private Meeting saveOneTimeGroup() {
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", 37.4979, 127.0276),
                LocalDate.of(2026, 12, 4),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
    assertThat(meeting.getMeetingAt()).isEqualTo(ONE_TIME_AT);
    return meeting;
  }

  private ResultActions list() throws Exception {
    return mockMvc.perform(
        get(BASE)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtProvider.issue(owner.getId()).token()));
  }

  /** 목록에 그룹 하나만 있을 때 그 항목의 다음 회차. */
  private void expectOnlyItemNext(ResultActions result, Meeting meeting, Instant at)
      throws Exception {
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].nextMeetingId").value(meeting.getId()))
        .andExpect(jsonPath("$.items[0].nextMeetingAt").value(at.toString()));
  }

  private void expectOnlyItemNoNext(ResultActions result) throws Exception {
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].nextMeetingId").value(nullValue()))
        .andExpect(jsonPath("$.items[0].nextMeetingAt").value(nullValue()));
  }

  // ---- 가장 이른 회차 ----

  @Test
  @DisplayName("다음 회차는 id 순서가 아니라 약속 시각이 가장 이른 시작 전 회차다")
  void list_recurringGroup_nextIsEarliestByMeetingAt() throws Exception {
    // given
    RecurringGroup group = saveRecurringGroup();

    // when
    ResultActions result = list();

    // then
    expectOnlyItemNext(result, group.meetings().get(0), FIRST);
  }

  @Test
  @DisplayName("다음 회차의 약속 일시는 UTC ISO-8601 문자열로 준다 (19:00 KST → 10:00Z)")
  void list_nextMeetingAt_serializedAsUtcIso8601() throws Exception {
    // given
    saveRecurringGroup();

    // when
    ResultActions result = list();

    // then
    result.andExpect(jsonPath("$.items[0].nextMeetingAt").value("2026-11-30T10:00:00Z"));
  }

  @Test
  @DisplayName("한 그룹에 약속 시각이 같은 시작 전 회차가 여럿이면 id 가 작은 회차가 다음 회차다")
  void list_sameMeetingAtTwice_nextIsSmallerId() throws Exception {
    // given: 일회성 그룹에 같은 약속 시각의 회차를 하나 더 둔다 (meetings 에는 (group_id, meeting_at) 유니크 제약이 없다).
    //   id 가 작은 회차를 나중에 넣어 테이블에서 뒤에 오게 한다. id 로 고르지 않고 읽은 순서대로 고르면 id 가 큰 회차가 나온다.
    Meeting later = saveOneTimeGroup();
    long smallerId = later.getId() - 1;
    jdbcTemplate.update(
        """
        insert into meetings (id, created_at, updated_at, absent_after_minutes, arrival_radius_m,
            grace_minutes, fine_amount, fine_type, penalty_text, meeting_at, latitude, longitude,
            place_name, status, group_id)
        select ?, created_at, updated_at, absent_after_minutes, arrival_radius_m, grace_minutes,
            fine_amount, fine_type, penalty_text, meeting_at, latitude, longitude, place_name,
            status, group_id
        from meetings where id = ?
        """,
        smallerId,
        later.getId());

    // when
    ResultActions result = list();

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(1)))
        .andExpect(jsonPath("$.items[0].nextMeetingId").value(smallerId))
        .andExpect(jsonPath("$.items[0].nextMeetingAt").value(ONE_TIME_AT.toString()));
  }

  @Test
  @DisplayName("여러 그룹이 한 페이지에 있으면 그룹마다 자기 회차 중에서 다음 회차를 고른다")
  void list_multipleGroups_eachGetsOwnNextMeeting() throws Exception {
    // given: 정기 모임의 첫 회차(11-30)가 일회성 약속(12-04)보다 이르다
    RecurringGroup recurring = saveRecurringGroup();
    Meeting oneTime = saveOneTimeGroup();

    // when
    ResultActions result = list();

    // then: id 내림차순이라 일회성 그룹이 먼저
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(2)))
        .andExpect(jsonPath("$.items[0].id").value(oneTime.getGroup().getId()))
        .andExpect(jsonPath("$.items[0].nextMeetingId").value(oneTime.getId()))
        .andExpect(jsonPath("$.items[0].nextMeetingAt").value(ONE_TIME_AT.toString()))
        .andExpect(jsonPath("$.items[1].id").value(recurring.groupId()))
        .andExpect(jsonPath("$.items[1].nextMeetingId").value(recurring.meetings().get(0).getId()))
        .andExpect(jsonPath("$.items[1].nextMeetingAt").value(FIRST.toString()));
  }

  @Test
  @DisplayName("다음 회차 조회는 넘긴 그룹의 회차만 돌려준다 (페이지 밖 그룹까지 읽지 않음)")
  void findNextByGroupIds_onlyRequestedGroups_returnsThoseOnly() {
    // given: 시작 전 회차가 있는 그룹 2개 중 일회성 그룹만 넘긴다
    saveRecurringGroup();
    Meeting oneTime = saveOneTimeGroup();
    Long oneTimeGroupId = oneTime.getGroup().getId();

    // when
    List<NextMeeting> result =
        meetingRepository.findNextByGroupIds(
            List.of(oneTimeGroupId), MeetingStatus.SCHEDULED, MutableClockConfig.NOW);

    // then
    assertThat(result).containsExactly(new NextMeeting(oneTimeGroupId, oneTime.getId(), ONE_TIME_AT));
  }

  // ---- 시작 경계 ----

  @Test
  @DisplayName("약속 시각 1마이크로초 전에는 그 회차가 아직 다음 회차다")
  void list_justBeforeMeetingAt_stillNext() throws Exception {
    // given
    RecurringGroup group = saveRecurringGroup();
    clock.setInstant(FIRST.minus(1, ChronoUnit.MICROS));

    // when
    ResultActions result = list();

    // then
    expectOnlyItemNext(result, group.meetings().get(0), FIRST);
  }

  @Test
  @DisplayName("약속 시각 정각부터는 스케줄러가 아직 시작 처리하지 않은 SCHEDULED 회차여도 다음 회차가 아니고 그다음 회차를 준다")
  void list_atMeetingAtBeforeSchedulerRuns_skipsToFollowingMeeting() throws Exception {
    // given
    RecurringGroup group = saveRecurringGroup();
    clock.setInstant(FIRST);

    // when
    ResultActions result = list();

    // then
    expectOnlyItemNext(result, group.meetings().get(1), SECOND);
    assertThat(meetingRepository.findById(group.meetings().get(0).getId()).orElseThrow().getStatus())
        .isEqualTo(MeetingStatus.SCHEDULED);
  }

  @Test
  @DisplayName("이미 시작 처리된(ONGOING) 회차는 서버 시각이 약속 시각 전이어도(인스턴스 간 시계 차이) 다음 회차가 아니다")
  void list_ongoingMeetingWhileServerClockBehind_skipped() throws Exception {
    // given: 시계가 앞선 인스턴스의 스케줄러가 첫 회차를 시작 처리했고, 목록 요청을 받은 인스턴스는 아직 약속 시각 전
    RecurringGroup group = saveRecurringGroup();
    attendanceDeadlineService.process(group.meetings().get(0).getId(), FIRST);
    clock.setInstant(FIRST.minusSeconds(1));
    assertThat(meetingRepository.findById(group.meetings().get(0).getId()).orElseThrow().getStatus())
        .isEqualTo(MeetingStatus.ONGOING);

    // when
    ResultActions result = list();

    // then
    expectOnlyItemNext(result, group.meetings().get(1), SECOND);
  }

  // ---- 남은 회차 없음 ----

  @Test
  @DisplayName("일회성 약속이 시작하면(약속 시각 정각부터) 다음 회차는 null 이다")
  void list_oneTimeMeetingStarted_nextIsNull() throws Exception {
    // given
    saveOneTimeGroup();
    clock.setInstant(ONE_TIME_AT);

    // when
    ResultActions result = list();

    // then
    expectOnlyItemNoNext(result);
  }

  @Test
  @DisplayName("정기 모임의 마지막 회차가 시작하면 기간이 끝나 다음 회차는 null 이다")
  void list_recurringLastMeetingStarted_nextIsNull() throws Exception {
    // given
    saveRecurringGroup();
    clock.setInstant(LAST);

    // when
    ResultActions result = list();

    // then
    expectOnlyItemNoNext(result);
  }

  @Test
  @DisplayName("정기 모임의 마지막 회차 1마이크로초 전에는 마지막 회차가 다음 회차다")
  void list_justBeforeRecurringLastMeeting_lastIsNext() throws Exception {
    // given
    RecurringGroup group = saveRecurringGroup();
    clock.setInstant(LAST.minus(1, ChronoUnit.MICROS));

    // when
    ResultActions result = list();

    // then
    expectOnlyItemNext(result, group.meetings().get(3), LAST);
  }
}
