package com.ontime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.ExcuseRequest;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.ExcuseRequestRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.function.Function;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 조회 API 의 쿼리 수 회귀 테스트 (#86). 멤버·회차·참석·빠지기 신청·원장·그룹이 늘어도 요청당 SQL 문 수가 같아야 한다. 행마다 연관
 * 엔티티를 지연 로딩하는 N+1 이 생기면 데이터가 늘어난 만큼 쿼리 수가 늘어 실패한다.
 *
 * <p>쿼리 수는 Hibernate {@link Statistics#getPrepareStatementCount()} 로 센다(인증 필터의 사용자 확인 포함). 정확한 개수가 아니라
 * "데이터가 늘어도 같다"를 본다. 쿼리를 하나 더 쓰는 변경은 이 테스트의 관심이 아니다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class ReadApiQueryCountTest {

  // 약속 2026-12-04 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분. 서버 시각(2026-11-25)은 빠지기 마감 전이다.
  private static final LocalDate MEETING_DATE = LocalDate.of(2026, 12, 4);
  private static final Instant LATE_FROM = Instant.parse("2026-12-04T10:05:00Z");
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-04T10:10:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-04T11:00:00Z");
  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  /** 데이터를 늘릴 때 더하는 현재 멤버 수. 행 수가 1 → 여러 개가 되어야 행마다 나가는 쿼리가 드러난다. */
  private static final int ADDED_MEMBERS = 4;

  /** 측정할 조회 API. 요청자는 방장이다. */
  enum ReadApi {
    USERS_ME(ids -> "/api/v1/users/me"),
    GROUP_LIST(ids -> "/api/v1/meeting-groups"),
    GROUP_DETAIL(ids -> "/api/v1/meeting-groups/" + ids.groupId()),
    MEMBER_LIST(ids -> "/api/v1/meeting-groups/" + ids.groupId() + "/members"),
    MEETING_LIST(ids -> "/api/v1/meeting-groups/" + ids.groupId() + "/meetings"),
    MEETING_DETAIL(ids -> "/api/v1/meetings/" + ids.meetingId()),
    EXCUSE_REQUEST_LIST(ids -> "/api/v1/meeting-groups/" + ids.groupId() + "/excuse-requests"),
    FINE_SUMMARY(ids -> "/api/v1/meeting-groups/" + ids.groupId() + "/fine-summary"),
    FINE_LEDGER(ids -> "/api/v1/meeting-groups/" + ids.groupId() + "/fine-ledger"),
    FINE_LEDGER_BY_USER_WITH_CURSOR(
        ids ->
            "/api/v1/meeting-groups/"
                + ids.groupId()
                + "/fine-ledger?userId="
                + ids.memberId()
                + "&cursor="
                + Long.MAX_VALUE);

    private final Function<Ids, String> url;

    ReadApi(Function<Ids, String> url) {
      this.url = url;
    }
  }

  /** URL 에 넣을 id. {@code memberId} 는 원장 사용자 필터에 쓴다(처음에는 방장, 늘린 뒤에는 원장이 있는 멤버). */
  record Ids(Long groupId, Long meetingId, Long memberId) {}

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private MutableClock clock;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private ExcuseRequestRepository excuseRequestRepository;
  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private EntityManagerFactory entityManagerFactory;
  @Autowired private JdbcTemplate jdbcTemplate;

  private Statistics statistics;
  private User owner;
  private MeetingGroup group;
  private Meeting firstMeeting;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    // 처음 상태: 방장 혼자인 그룹 하나, 방장만 참석하는 회차 하나. 빠지기 신청과 원장은 없다.
    owner = userRepository.save(User.create("방장"));
    group = saveGroupOwnedBy(owner);
    firstMeeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(firstMeeting, owner));
  }

  @AfterEach
  void tearDown() {
    statistics.setStatisticsEnabled(false);
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @EnumSource(ReadApi.class)
  @DisplayName("조회 API 의 쿼리 수는 멤버·회차·빠지기 신청·원장·그룹이 늘어도 같다 (N+1 없음)")
  void readApi_queryCount_doesNotGrowWithData(ReadApi api) throws Exception {
    // given
    long before = queryCountOf(api, new Ids(group.getId(), firstMeeting.getId(), owner.getId()));
    User memberWithLedger = growData();

    // when
    long after =
        queryCountOf(api, new Ids(group.getId(), firstMeeting.getId(), memberWithLedger.getId()));

    // then
    assertThat(after).as("%s 쿼리 수", api).isEqualTo(before);
  }

  /**
   * 데이터를 늘린다. 쿼리 수가 행 수에 따라 늘어나는지 보려고, 응답에 나오는 연관 엔티티(사용자, 회차, 원래 원장 행)가 행마다 서로 다르게
   * 만든다.
   *
   * <ul>
   *   <li>현재 멤버 {@value #ADDED_MEMBERS}명: 첫 회차에 READY 참석 + 빠지기 신청(PENDING)
   *   <li>회차 2개 더: 모든 멤버가 지각 도착한 회차, 결석한 회차 → 멤버마다 CHARGE 2건
   *   <li>WAIVE 1건(첫 멤버의 지각), 멤버마다 PAYMENT 1건
   *   <li>나간 사용자 1명: 지각 CHARGE 를 남기고 그룹을 나감 (요약에 currentMember=false 로 나온다)
   *   <li>방장이 방장인 그룹 2개 더 (그룹 목록)
   * </ul>
   *
   * @return 원장이 있는 첫 멤버
   */
  private User growData() {
    Meeting lateMeeting = meetingRepository.save(Meeting.oneTimeOf(group));
    Meeting absentMeeting = meetingRepository.save(Meeting.oneTimeOf(group));
    attendanceRepository.save(Attendance.ready(lateMeeting, owner));
    attendanceRepository.save(Attendance.ready(absentMeeting, owner));

    User first = null;
    for (int i = 1; i <= ADDED_MEMBERS; i++) {
      User member = userRepository.save(User.create("멤버" + i));
      groupMemberRepository.save(GroupMember.member(group, member));
      Attendance ready = attendanceRepository.save(Attendance.ready(firstMeeting, member));
      excuseRequestRepository.save(ExcuseRequest.request(ready, "사정" + i, MutableClockConfig.NOW));
      Long lateCharge = chargeLate(lateMeeting, member);
      chargeAbsent(absentMeeting, member);
      insertLedger("PAYMENT", member, 1000, null);
      if (first == null) {
        first = member;
        insertLedger("WAIVE", member, 3000, lateCharge);
      }
    }

    User former = userRepository.save(User.create("나간사람"));
    groupMemberRepository.save(GroupMember.member(group, former));
    chargeLate(lateMeeting, former);
    jdbcTemplate.update(
        "delete from group_members where group_id = ? and user_id = ?",
        group.getId(),
        former.getId());

    saveGroupOwnedBy(owner);
    saveGroupOwnedBy(owner);
    return first;
  }

  private MeetingGroup saveGroupOwnedBy(User user) {
    MeetingGroup saved =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", LAT, LNG),
                MEETING_DATE,
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(saved, user));
    return saved;
  }

  /** 회차에서 지각 도착한 참석 행과 CHARGE(LATE) 를 만들고 원장 id 를 돌려준다. */
  private Long chargeLate(Meeting meeting, User user) {
    Attendance attendance = Attendance.ready(meeting, user);
    attendance.arrive(ARRIVED_LATE_AT, LAT, LNG);
    attendanceRepository.save(attendance);
    return fineLedgerRepository.save(FineLedger.charge(attendance, ABSENT_FROM)).getId();
  }

  /** 회차에서 결석한 참석 행과 CHARGE(ABSENT) 를 만든다. */
  private void chargeAbsent(Meeting meeting, User user) {
    Attendance attendance = Attendance.ready(meeting, user);
    attendance.markLate(LATE_FROM);
    attendance.markAbsent(ABSENT_FROM);
    attendanceRepository.save(attendance);
    fineLedgerRepository.save(FineLedger.charge(attendance, ABSENT_FROM));
  }

  /** WAIVE/PAYMENT 를 SQL 로 넣는다. (조회만 보려고 서비스의 잔액 검사를 거치지 않는다) */
  private void insertLedger(String type, User user, long amount, Long refLedgerId) {
    jdbcTemplate.update(
        """
        insert into fine_ledger (group_id, user_id, type, amount, ref_ledger_id, created_at)
        values (?, ?, ?, ?, ?, ?)
        """,
        group.getId(),
        user.getId(),
        type,
        amount,
        refLedgerId,
        Timestamp.from(ABSENT_FROM));
  }

  /** 방장으로 조회해 200 인지 확인하고, 그 요청이 준비한 SQL 문 수를 돌려준다. */
  private long queryCountOf(ReadApi api, Ids ids) throws Exception {
    String bearer = "Bearer " + jwtProvider.issue(owner.getId()).token();
    statistics.setStatisticsEnabled(true);
    statistics.clear();
    mockMvc
        .perform(get(api.url.apply(ids)).header(HttpHeaders.AUTHORIZATION, bearer))
        .andExpect(status().isOk());
    long count = statistics.getPrepareStatementCount();
    statistics.setStatisticsEnabled(false);
    return count;
  }
}
