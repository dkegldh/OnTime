package com.ontime.meeting.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.meeting.service.AttendanceDeadlineService;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/**
 * 도착 요청과 지각 스케줄러가 같은 참석 행을 바꿀 때, 실제 요청 경로에서 도착 쪽이 {@code 409 CONCURRENT_UPDATE} 를 받는지 본다.
 *
 * <p>{@code AttendanceDeadlineConcurrencyTest} 는 도착을 바깥 트랜잭션 안에서 실행해 커밋 시점을 테스트가 정한다. 여기서는 바깥
 * 트랜잭션 없이 MockMvc 로 요청을 보내, 서비스의 {@code @Transactional} 이 스스로 커밋하다 난 충돌이 예외 핸들러를 거쳐 응답이
 * 되는 경로를 확인한다. 도착이 참석 행을 읽은 직후 멈추는 지점은 {@link AttendanceRepository} spy 로 만든다.
 *
 * <p>스레드마다 별도 트랜잭션이어야 경합이 재현되므로 클래스에 {@code @Transactional} 을 붙이지 않고 {@code @AfterEach} 에서
 * 정리한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class ArriveConcurrentUpdateResponseTest {

  // 약속 2026-12-31 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분. (기대값은 손으로 계산한 상수)
  private static final Instant AFTER_GRACE = Instant.parse("2026-12-31T10:10:00Z");
  private static final double PLACE_LAT = 37.4979;
  private static final double PLACE_LNG = 127.0276;

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private AttendanceDeadlineService attendanceDeadlineService;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @MockitoSpyBean private AttendanceRepository attendanceRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private MutableClock clock;

  private User owner;
  private Meeting meeting;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    owner = userRepository.save(User.create("방장"));
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", PLACE_LAT, PLACE_LNG),
                LocalDate.of(2026, 12, 31),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(meeting, owner));
  }

  @AfterEach
  void tearDown() {
    // 재시도 뒤 스케줄러가 원장(append-only) 행을 만들 수 있으므로 전체 테이블을 비운다.
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  private ResultActions arrive() throws Exception {
    return mockMvc.perform(
        post("/api/v1/meetings/" + meeting.getId() + "/arrive")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtProvider.issue(owner.getId()).token())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                objectMapper.writeValueAsString(
                    Map.of("latitude", PLACE_LAT, "longitude", PLACE_LNG))));
  }

  /**
   * 도착 요청을 보내고, 그 요청이 참석 행 READY(v0)를 읽은 직후 멈춘 사이 스케줄러가 같은 행을 LATE(v1)로 커밋하게 한 뒤 도착을
   * 이어서 진행시킨다. 도착은 바깥 트랜잭션 없이 서비스의 {@code @Transactional} 이 스스로 커밋한다.
   *
   * <p>멈추는 지점은 다음 한 번의 {@code findWithUserByMeetingIdAndUserId} 다. 그 뒤 조회(재시도)는 그대로 실제
   * repository 로 간다. 도착이 조회 전에 실패해도(인증 실패 등) 대기가 풀려 실제 원인이 {@code arrival.get()} 에서 드러나고,
   * 중간에 실패해도 도착 스레드를 풀어 둔다.
   *
   * @return 도착 요청의 결과
   */
  private ResultActions arriveWhileSchedulerCommitsLate() throws Exception {
    CountDownLatch loaded = new CountDownLatch(1);
    CountDownLatch resume = new CountDownLatch(1);
    pauseNextArrivalLoad(loaded, resume);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<ResultActions> arrival =
          executor.submit(
              () -> {
                try {
                  return arrive();
                } finally {
                  loaded.countDown();
                }
              });
      assertThat(loaded.await(30, TimeUnit.SECONDS)).isTrue();
      attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE);
      resume.countDown();
      return arrival.get(30, TimeUnit.SECONDS);
    } finally {
      resume.countDown();
      executor.shutdownNow();
    }
  }

  /**
   * 다음 한 번의 도착 조회만, 실제 조회를 마친 뒤 {@code loaded} 를 열고 {@code resume} 이 열릴 때까지 멈추게 한다.
   *
   * <p>repository 는 인터페이스 프록시라 {@code callRealMethod} 를 쓸 수 없다. Spring Framework 7.1 의 {@code
   * MockitoSpyBeanOverrideHandler} 가 JDK 프록시 spy 의 기본 응답으로 {@code AdditionalAnswers.delegatesTo(실제 빈)} 을
   * 걸어 두므로, 그 기본 응답으로 실제 조회를 한다. 업그레이드로 이 구현이 바뀌어 기본 응답이 위임하지 않게 되면 원인을 알기 어려운
   * 실패(null 조회) 대신 아래 검사에서 바로 실패한다.
   */
  private void pauseNextArrivalLoad(CountDownLatch loaded, CountDownLatch resume) {
    // stub 을 걸기 전에, 기본 응답으로 한 조회가 실제 행을 돌려주는지 본다. (위임이 아니면 비어 있다)
    assertThat(attendanceRepository.findWithUserByMeetingIdAndUserId(meeting.getId(), owner.getId()))
        .as("@MockitoSpyBean 의 프록시 spy 기본 응답이 실제 빈으로 위임해야 한다")
        .isPresent();
    Answer<?> delegateToRealBean =
        Mockito.mockingDetails(attendanceRepository).getMockCreationSettings().getDefaultAnswer();
    AtomicBoolean paused = new AtomicBoolean(false);
    doAnswer(
            invocation -> {
              Object result = delegateToRealBean.answer(invocation);
              if (paused.compareAndSet(false, true)) {
                loaded.countDown();
                assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue();
              }
              return result;
            })
        .when(attendanceRepository)
        .findWithUserByMeetingIdAndUserId(anyLong(), anyLong());
  }

  private Map<String, Object> attendanceRow() {
    return jdbcTemplate.queryForMap(
        "select status, arrived_at, version from attendances where meeting_id = ?",
        meeting.getId());
  }

  private long ledgerCount() {
    return jdbcTemplate.queryForObject(
        "select count(*) from fine_ledger where meeting_id = ?", Long.class, meeting.getId());
  }

  @Test
  @DisplayName("도착 요청이 READY를 읽은 뒤 스케줄러가 먼저 LATE로 커밋하면, 도착 요청은 409 CONCURRENT_UPDATE를 받고 LATE가 남는다")
  void arrive_schedulerCommitsAfterArrivalLoaded_respondsConcurrentUpdate() throws Exception {
    // given: 유예가 지났고 결석 전
    clock.setInstant(AFTER_GRACE);

    // when: 도착이 READY(v0)를 읽은 뒤 스케줄러가 LATE(v1)로 커밋하고, 도착이 READY → LATE_ARRIVED 를 커밋하려 한다
    ResultActions result = arriveWhileSchedulerCommitsLate();

    // then: @Version 이 없으면 도착이 LATE를 덮어써 200이고, 충돌이 409로 바뀌지 않으면 요청 처리 중 예외가 그대로 던져진다
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONCURRENT_UPDATE"))
        .andExpect(jsonPath("$.message").value("다른 요청과 동시에 바뀌었어요. 다시 시도해 주세요."));
    Map<String, Object> row = attendanceRow();
    assertThat(row.get("status")).isEqualTo("LATE");
    assertThat(row.get("arrived_at")).isNull();
    assertThat(row.get("version")).isEqualTo(1L);
    // LATE 인 동안에는 부과하지 않는다
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("409 CONCURRENT_UPDATE를 받은 뒤 다시 도착하면 LATE에서 LATE_ARRIVED로 성공한다 (재시도 안내가 유효함)")
  void arrive_retryAfterConcurrentUpdate_becomesLateArrived() throws Exception {
    // given: 위와 같은 충돌로 도착 요청이 409를 받았다
    clock.setInstant(AFTER_GRACE);
    arriveWhileSchedulerCommitsLate().andExpect(status().isConflict());

    // when: 사용자가 1분 뒤 다시 누른다 (결석 시각 11:00Z 전)
    Instant retryAt = Instant.parse("2026-12-31T10:11:00Z");
    clock.setInstant(retryAt);
    ResultActions retry = arrive();

    // then
    retry
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("LATE_ARRIVED"))
        .andExpect(jsonPath("$.arrivedAt").value("2026-12-31T10:11:00Z"));
    Map<String, Object> row = attendanceRow();
    assertThat(row.get("status")).isEqualTo("LATE_ARRIVED");
    assertThat(((Timestamp) row.get("arrived_at")).toInstant()).isEqualTo(retryAt);
    assertThat(row.get("version")).isEqualTo(2L);
  }
}
