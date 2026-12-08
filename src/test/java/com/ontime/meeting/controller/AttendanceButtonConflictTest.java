package com.ontime.meeting.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
 * 출발/도착 요청이 지각 스케줄러나 같은 사용자의 다른 요청과 같은 참석 행을 바꿀 때, 실제 요청 경로에서 서버가 한 번 다시 판정해
 * 그 시점에 처음 누른 것과 같은 응답을 주는지 본다. (#65)
 *
 * <p>바깥 트랜잭션 없이 MockMvc 로 요청을 보내, 서비스의 {@code @Transactional} 이 스스로 커밋하다 난 충돌이 재시도 계층
 * ({@code AttendanceButtonService}) 과 예외 핸들러를 거쳐 응답이 되는 경로를 확인한다. 요청이 참석 행을 읽은 직후 멈추는
 * 지점은 {@link AttendanceRepository} spy 로 만든다.
 *
 * <p>스레드마다 별도 트랜잭션이어야 경합이 재현되므로 클래스에 {@code @Transactional} 을 붙이지 않고 {@code @AfterEach} 에서
 * 정리한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class AttendanceButtonConflictTest {

  // 약속 2026-12-31 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분, 지각비 3,000원. (기대값은 손으로 계산한 상수)
  private static final Instant GRACE_END = Instant.parse("2026-12-31T10:05:00Z");
  private static final Instant AFTER_GRACE = Instant.parse("2026-12-31T10:10:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-31T11:00:00Z");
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

  /** 실제로 멈췄던 조회 수. 재시도가 일어났는지(두 번째 조회까지 갔는지) 확인할 때 쓴다. */
  private final AtomicInteger pausedLoads = new AtomicInteger();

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
    // 스케줄러가 원장(append-only) 행을 만들므로 전체 테이블을 비운다.
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  // ---- 요청 ----

  private String bearer() {
    return "Bearer " + jwtProvider.issue(owner.getId()).token();
  }

  private ResultActions arrive() throws Exception {
    return mockMvc.perform(
        post("/api/v1/meetings/" + meeting.getId() + "/arrive")
            .header(HttpHeaders.AUTHORIZATION, bearer())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                objectMapper.writeValueAsString(
                    Map.of("latitude", PLACE_LAT, "longitude", PLACE_LNG))));
  }

  private ResultActions depart() throws Exception {
    return mockMvc.perform(
        post("/api/v1/meetings/" + meeting.getId() + "/depart")
            .header(HttpHeaders.AUTHORIZATION, bearer()));
  }

  // ---- 경합 재현 ----

  /**
   * {@code press} 요청을 별도 스레드에서 보내고, 그 스레드의 참석 행 조회(처음 시도, 재시도 순)가 끝날 때마다 멈춘다. i번째로 멈춘 사이
   * {@code commitsWhilePaused[i]} 를 실행(커밋)한 뒤 요청을 이어서 진행시킨다. 멈추는 조회 수는 {@code commitsWhilePaused}
   * 의 개수이고, 그 뒤 조회와 다른 스레드(스케줄러, 이긴 쪽 요청)의 조회는 그대로 실제 repository 로 간다.
   *
   * <p>요청이 멈춤 지점에 가기 전에 끝나도(재시도 없음, 인증 실패 등) 대기가 풀려 실제 결과가 드러나고, 중간에 실패해도 요청
   * 스레드를 풀어 둔다. 멈춤 지점에 실제로 간 횟수는 {@link #pausedLoads} 로 확인한다.
   *
   * @return 요청의 결과
   */
  private ResultActions pressWhileOthersCommit(
      Callable<ResultActions> press, Runnable... commitsWhilePaused) throws Exception {
    int pauses = commitsWhilePaused.length;
    List<CountDownLatch> loaded = new ArrayList<>();
    List<CountDownLatch> resume = new ArrayList<>();
    for (int i = 0; i < pauses; i++) {
      loaded.add(new CountDownLatch(1));
      resume.add(new CountDownLatch(1));
    }
    AtomicReference<Thread> pressThread = new AtomicReference<>();
    pauseLoads(pressThread, loaded, resume);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<ResultActions> request =
          executor.submit(
              () -> {
                pressThread.set(Thread.currentThread());
                try {
                  return press.call();
                } finally {
                  loaded.forEach(CountDownLatch::countDown);
                }
              });
      for (int i = 0; i < pauses; i++) {
        assertThat(loaded.get(i).await(30, TimeUnit.SECONDS)).isTrue();
        commitsWhilePaused[i].run();
        resume.get(i).countDown();
      }
      return request.get(30, TimeUnit.SECONDS);
    } finally {
      resume.forEach(CountDownLatch::countDown);
      executor.shutdownNow();
    }
  }

  /**
   * {@code pressThread} 의 처음 {@code loaded.size()} 번의 참석 행 조회만, 실제 조회를 마친 뒤 i번째 {@code loaded} 를 열고
   * i번째 {@code resume} 이 열릴 때까지 멈추게 한다. 호출 순서가 아니라 스레드로 거르므로, 다른 스레드가 같은 조회를 해도 멈춤
   * 순서가 밀리지 않는다.
   *
   * <p>repository 는 인터페이스 프록시라 {@code callRealMethod} 를 쓸 수 없다. Spring Framework 7.1 의 {@code
   * MockitoSpyBeanOverrideHandler} 가 JDK 프록시 spy 의 기본 응답으로 {@code AdditionalAnswers.delegatesTo(실제 빈)} 을
   * 걸어 두므로, 그 기본 응답으로 실제 조회를 한다.
   */
  private void pauseLoads(
      AtomicReference<Thread> pressThread,
      List<CountDownLatch> loaded,
      List<CountDownLatch> resume) {
    // stub 을 걸기 전에, 기본 응답으로 한 조회가 실제 행을 돌려주는지 본다. (위임이 아니면 비어 있다)
    assertThat(attendanceRepository.findWithUserByMeetingIdAndUserId(meeting.getId(), owner.getId()))
        .as("@MockitoSpyBean 의 프록시 spy 기본 응답이 실제 빈으로 위임해야 한다")
        .isPresent();
    Answer<?> delegateToRealBean =
        Mockito.mockingDetails(attendanceRepository).getMockCreationSettings().getDefaultAnswer();
    AtomicInteger calls = new AtomicInteger();
    doAnswer(
            invocation -> {
              Object result = delegateToRealBean.answer(invocation);
              if (Thread.currentThread() != pressThread.get()) {
                return result;
              }
              int call = calls.getAndIncrement();
              if (call < loaded.size()) {
                pausedLoads.incrementAndGet();
                loaded.get(call).countDown();
                assertThat(resume.get(call).await(30, TimeUnit.SECONDS)).isTrue();
              }
              return result;
            })
        .when(attendanceRepository)
        .findWithUserByMeetingIdAndUserId(anyLong(), anyLong());
  }

  /**
   * 서버 시계를 {@code now} 로 옮기고 그 시각 기준으로 스케줄러를 한 번 실행한다(회차 단위 트랜잭션으로 커밋). 스케줄러가 커밋한
   * 뒤에 이어지는 재시도는 그만큼 늦은 서버 시각으로 판정된다는 실제 순서를 재현한다.
   */
  private Runnable schedulerAt(Instant now) {
    return () -> {
      clock.setInstant(now);
      attendanceDeadlineService.process(meeting.getId(), now);
    };
  }

  /** 다른 요청이 같은 참석 행을 바꿔 커밋한 것처럼 버전만 올린다. */
  private Runnable otherWriterBumpsVersion() {
    return () ->
        jdbcTemplate.update(
            "update attendances set version = version + 1 where meeting_id = ?", meeting.getId());
  }

  // ---- 조회 ----

  private Map<String, Object> attendanceRow() {
    return jdbcTemplate.queryForMap(
        "select status, departed_at, arrived_at, version from attendances where meeting_id = ?",
        meeting.getId());
  }

  private List<Map<String, Object>> ledgers() {
    return jdbcTemplate.queryForList(
        "select reason, amount from fine_ledger where meeting_id = ? order by id", meeting.getId());
  }

  private static Instant instantOf(Object timestamp) {
    return ((Timestamp) timestamp).toInstant();
  }

  // ---- 테스트 ----

  @Test
  @DisplayName("도착이 READY를 읽은 뒤 스케줄러가 먼저 LATE로 커밋하면, 서버가 다시 판정해 409 없이 바로 LATE_ARRIVED로 응답한다")
  void arrive_schedulerCommitsLateAfterLoaded_retriesAndBecomesLateArrived() throws Exception {
    // given: 유예가 지났고 결석 전
    clock.setInstant(AFTER_GRACE);

    // when: 첫 시도가 READY(v0)를 읽은 사이 스케줄러가 LATE(v1)로 커밋 → 첫 시도 충돌 → 다시 판정
    ResultActions result = pressWhileOthersCommit(this::arrive, schedulerAt(AFTER_GRACE));

    // then: 다시 판정한 결과 LATE_ARRIVED (재시도를 없애면 409 CONCURRENT_UPDATE 가 되어 실패)
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("LATE_ARRIVED"))
        .andExpect(jsonPath("$.arrivedAt").value("2026-12-31T10:10:00Z"));
    Map<String, Object> row = attendanceRow();
    assertThat(row.get("status")).isEqualTo("LATE_ARRIVED");
    assertThat(instantOf(row.get("arrived_at"))).isEqualTo(AFTER_GRACE);
    // READY → LATE(스케줄러) → LATE_ARRIVED(재시도). 첫 시도는 반영되지 않았다
    assertThat(row.get("version")).isEqualTo(2L);
    // LATE 인 동안에는 부과하지 않았고, 다음 실행에서 지각비 1건만 부과된다
    assertThat(ledgers()).isEmpty();
    attendanceDeadlineService.process(meeting.getId(), AFTER_GRACE.plusSeconds(60));
    assertThat(ledgers())
        .extracting(l -> l.get("reason"), l -> l.get("amount"))
        .containsExactly(tuple("LATE", 3000L));
  }

  @Test
  @DisplayName("유예 끝 1초 전 도착이 READY를 읽은 뒤 스케줄러가 유예 끝에 LATE로 커밋하면, 다시 판정한 서버 시각(유예 끝)으로 LATE_ARRIVED를 기록한다")
  void arrive_oneSecondBeforeGraceEnd_schedulerCommitsLate_retryRecordsServerTimeAtRetry()
      throws Exception {
    // given: 유예 끝 1초 전(10:04:59)에 약속 장소에서 도착을 누른다
    clock.setInstant(GRACE_END.minusSeconds(1));

    // when: 첫 시도가 READY(v0)를 읽은 사이 서버 시각이 유예 끝(10:05:00)이 되고 스케줄러가 LATE(v1)를 커밋
    ResultActions result = pressWhileOthersCommit(this::arrive, schedulerAt(GRACE_END));

    // then: 재판정 시각 10:05:00 으로 LATE_ARRIVED. 첫 시도 시각(10:04:59)을 다시 쓰면 "유예 전 도착"으로 기록된 지각이
    // 되어 기록과 판정이 어긋난다
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("LATE_ARRIVED"))
        .andExpect(jsonPath("$.arrivedAt").value("2026-12-31T10:05:00Z"));
    Map<String, Object> row = attendanceRow();
    assertThat(row.get("status")).isEqualTo("LATE_ARRIVED");
    assertThat(instantOf(row.get("arrived_at"))).isEqualTo(GRACE_END);
    assertThat(row.get("version")).isEqualTo(2L);
  }

  @Test
  @DisplayName("결석 1초 전 도착이 READY를 읽은 뒤 스케줄러가 먼저 ABSENT로 커밋하면, 다시 판정해 \"다시 시도\" 안내 없이 바로 INVALID_STATE로 거절한다")
  void arrive_schedulerCommitsAbsentAfterLoaded_retriesAndRejectedInvalidState()
      throws Exception {
    // given: 결석 1초 전(10:59:59)에 약속 장소에서 도착을 누른다
    clock.setInstant(ABSENT_FROM.minusSeconds(1));

    // when: 첫 시도가 READY(v0)를 읽은 사이 서버 시각이 결석 시각(11:00)이 되고 스케줄러가 ABSENT(v1) + 결석비를 커밋
    ResultActions result = pressWhileOthersCommit(this::arrive, schedulerAt(ABSENT_FROM));

    // then: 재판정은 바뀐 상태(ABSENT)로 거절된다. 결석 시각 뒤에 누른 것과 같은 INVALID_STATE
    // (재시도를 없애면 다시 눌러도 거절되는데 "다시 시도해 주세요"라고 안내하는 409 CONCURRENT_UPDATE 가 되어 실패)
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"))
        .andExpect(jsonPath("$.message").value("지금은 할 수 없는 동작이에요."));
    // 거절된 재판정은 아무것도 바꾸지 않는다: 스케줄러가 커밋한 결석과 결석비 1건 그대로
    Map<String, Object> row = attendanceRow();
    assertThat(row.get("status")).isEqualTo("ABSENT");
    assertThat(row.get("arrived_at")).isNull();
    assertThat(row.get("version")).isEqualTo(1L);
    assertThat(ledgers())
        .extracting(l -> l.get("reason"), l -> l.get("amount"))
        .containsExactly(tuple("ABSENT", 6000L));
  }

  @Test
  @DisplayName("유예 끝 1초 전 출발이 READY를 읽은 뒤 스케줄러가 먼저 LATE로 커밋하면, 다시 판정해 \"다시 시도\" 안내 없이 바로 INVALID_STATE로 거절한다")
  void depart_schedulerCommitsLateAfterLoaded_retriesAndRejectedInvalidState() throws Exception {
    // given: 유예 끝 1초 전(10:04:59)에 출발을 누른다
    clock.setInstant(GRACE_END.minusSeconds(1));

    // when: 첫 시도가 READY(v0)를 읽은 사이 서버 시각이 유예 끝(10:05)이 되고 스케줄러가 LATE(v1)를 커밋
    ResultActions result = pressWhileOthersCommit(this::depart, schedulerAt(GRACE_END));

    // then: 재판정은 바뀐 상태(LATE)로 거절된다. 유예 끝 뒤에 누른 것과 같은 INVALID_STATE
    // (재시도를 없애면 409 CONCURRENT_UPDATE "다시 시도해 주세요" 가 되어 실패)
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"))
        .andExpect(jsonPath("$.message").value("지금은 할 수 없는 동작이에요."));
    Map<String, Object> row = attendanceRow();
    assertThat(row.get("status")).isEqualTo("LATE");
    assertThat(row.get("departed_at")).isNull();
    assertThat(row.get("version")).isEqualTo(1L);
    assertThat(ledgers()).isEmpty();
  }

  @Test
  @DisplayName("같은 사용자의 출발 두 번이 겹치면, 먼저 커밋한 쪽만 MOVING이 되고 진 쪽은 다시 판정해 이미 출발한 INVALID_STATE로 거절한다")
  void depart_duplicateClick_loserRetriesAndRejectedInvalidState() throws Exception {
    // given: 약속 1시간 전, 버튼이 열려 있다
    Instant now = Instant.parse("2026-12-31T09:00:00Z");
    clock.setInstant(now);
    List<ResultActions> winner = new ArrayList<>();

    // when: 첫 출발이 READY(v0)를 읽은 사이 두 번째 출발이 MOVING(v1)으로 커밋
    ResultActions loser =
        pressWhileOthersCommit(
            this::depart,
            () -> {
              try {
                winner.add(depart());
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            });

    // then: 진 쪽은 다시 판정해 이미 출발한 상태(MOVING)로 거절된다
    // (재시도를 없애면 진 쪽이 409 CONCURRENT_UPDATE 가 되어 실패)
    winner.get(0).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("MOVING"));
    loser
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("INVALID_STATE"))
        .andExpect(jsonPath("$.message").value("지금은 할 수 없는 동작이에요."));
    Map<String, Object> row = attendanceRow();
    assertThat(row.get("status")).isEqualTo("MOVING");
    assertThat(instantOf(row.get("departed_at"))).isEqualTo(now);
    // 출발은 한 번만 반영됐다
    assertThat(row.get("version")).isEqualTo(1L);
  }

  @Test
  @DisplayName("다시 판정도 충돌하면 더 재시도하지 않고 409 CONCURRENT_UPDATE로 응답하며, 도착은 반영되지 않는다")
  void arrive_retryAlsoConflicts_respondsConcurrentUpdate() throws Exception {
    // given: 유예가 지났고 결석 전
    clock.setInstant(AFTER_GRACE);

    // when: 첫 시도 사이 스케줄러가 LATE(v1)로, 재시도 사이 다른 요청이 같은 행(v2)을 커밋
    ResultActions result =
        pressWhileOthersCommit(this::arrive, schedulerAt(AFTER_GRACE), otherWriterBumpsVersion());

    // then: 재시도까지 실제로 갔고(멈춤 2번), 두 번째 충돌은 그대로 409 CONCURRENT_UPDATE 가 된다
    // (재시도를 더 하면 세 번째 시도는 멈추지 않아 200 LATE_ARRIVED 가 되어 실패)
    assertThat(pausedLoads.get()).isEqualTo(2);
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONCURRENT_UPDATE"))
        .andExpect(jsonPath("$.message").value("다른 요청과 동시에 바뀌었어요. 다시 시도해 주세요."));
    Map<String, Object> row = attendanceRow();
    assertThat(row.get("status")).isEqualTo("LATE");
    assertThat(row.get("arrived_at")).isNull();
    assertThat(row.get("version")).isEqualTo(2L);
  }
}
