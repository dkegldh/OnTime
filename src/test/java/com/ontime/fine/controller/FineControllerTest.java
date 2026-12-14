package com.ontime.fine.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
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
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 벌금 요약과 원장 내역 통합 테스트. 실제 PostgreSQL. 원장 CHARGE 는 엔티티 팩토리({@link FineLedger#charge})로, 요약 계산만
 * 보려는 WAIVE/PAYMENT 는 잔액 검사를 거치지 않도록 SQL 로 넣는다. (면제·납부 API 는 {@code FineCommandControllerTest})
 * 기대값은 손으로 계산한 상수.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class FineControllerTest {

  private static final String GROUPS = "/api/v1/meeting-groups";

  // 약속 2026-12-04 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분, 지각비 3,000원 (결석 6,000원)
  private static final LocalDate MEETING_DATE = LocalDate.of(2026, 12, 4);
  private static final Instant LATE_FROM = Instant.parse("2026-12-04T10:05:00Z");
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-04T10:10:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-04T11:00:00Z");
  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private MutableClock clock;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private GroupMemberRepository groupMemberRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private TransactionTemplate transactionTemplate;
  @Autowired private JdbcTemplate jdbcTemplate;

  private User owner;
  private User member;
  private MeetingGroup group;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    owner = userRepository.save(User.create("방장"));
    member = userRepository.save(User.create("멤버"));
    group = saveGroup(FineRule.money(3000));
    groupMemberRepository.save(GroupMember.owner(group, owner));
    groupMemberRepository.save(GroupMember.member(group, member));
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  // ---- 준비 ----

  private MeetingGroup saveGroup(FineRule fineRule) {
    return meetingGroupRepository.save(
        MeetingGroup.createOneTime(
            "금요일 모임",
            Place.of("강남역", LAT, LNG),
            MEETING_DATE,
            LocalTime.of(19, 0),
            ArrivalRule.of(5, 60, 200),
            fineRule,
            MutableClockConfig.NOW));
  }

  private User saveUser(String nickname) {
    return userRepository.save(User.create(nickname));
  }

  private User saveUser(String nickname, String profileImageUrl) {
    return userRepository.save(User.create(nickname, profileImageUrl));
  }

  /** 새 회차에서 지각 도착한 행에 CHARGE(사유 LATE) 를 기록하고 원장 id 를 돌려준다. */
  private Long chargeLate(MeetingGroup group, User user) {
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    Attendance attendance = Attendance.ready(meeting, user);
    attendance.arrive(ARRIVED_LATE_AT, LAT, LNG);
    attendanceRepository.save(attendance);
    return fineLedgerRepository.save(FineLedger.charge(attendance, ABSENT_FROM)).getId();
  }

  /** 새 회차에서 결석한 행에 CHARGE(사유 ABSENT) 를 기록하고 원장 id 를 돌려준다. */
  private Long chargeAbsent(MeetingGroup group, User user) {
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    Attendance attendance = Attendance.ready(meeting, user);
    attendance.markLate(LATE_FROM);
    attendance.markAbsent(ABSENT_FROM);
    attendanceRepository.save(attendance);
    return fineLedgerRepository.save(FineLedger.charge(attendance, ABSENT_FROM)).getId();
  }

  /** WAIVE/PAYMENT 를 SQL 로 넣는다. (요약 계산만 보려고 서비스의 잔액 검사를 거치지 않는다) */
  private Long insertLedger(String type, User user, long amount, Long refLedgerId) {
    return jdbcTemplate.queryForObject(
        """
        insert into fine_ledger (group_id, user_id, type, amount, ref_ledger_id, created_at)
        values (?, ?, ?, ?, ?, ?) returning id
        """,
        Long.class,
        group.getId(),
        user.getId(),
        type,
        amount,
        refLedgerId,
        Timestamp.from(ABSENT_FROM));
  }

  private void leave(User user) {
    transactionTemplate.executeWithoutResult(
        s ->
            groupMemberRepository.delete(
                groupMemberRepository
                    .findByGroupIdAndUserId(group.getId(), user.getId())
                    .orElseThrow()));
  }

  /** 지금 서버 시각으로 발급한 액세스 토큰의 Authorization 헤더 값. */
  private String bearer(Long userId) {
    return "Bearer " + jwtProvider.issue(userId).token();
  }

  private ResultActions summary(User requester, Long groupId) throws Exception {
    return mockMvc.perform(
        get(GROUPS + "/" + groupId + "/fine-summary")
            .header(HttpHeaders.AUTHORIZATION, bearer(requester.getId())));
  }

  private ResultActions ledger(User requester, Long groupId, String query) throws Exception {
    return mockMvc.perform(
        get(GROUPS + "/" + groupId + "/fine-ledger" + query)
            .header(HttpHeaders.AUTHORIZATION, bearer(requester.getId())));
  }

  // ---- 요약 ----

  @Test
  @DisplayName("MONEY 그룹: 지각 1건(3,000) + 결석 1건(6,000)은 부과 9,000원, 잔액 9,000원이고 벌칙 횟수는 0이다")
  void summary_money_sumsLateAndDoubleAbsent() throws Exception {
    // given
    chargeLate(group, member);
    chargeAbsent(group, member);

    // when, then
    summary(owner, group.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fineType").value("MONEY"))
        .andExpect(jsonPath("$.penaltyText").value(nullValue()))
        .andExpect(jsonPath("$.members", hasSize(2)))
        .andExpect(jsonPath("$.members[1].userId").value(member.getId()))
        .andExpect(jsonPath("$.members[1].nickname").value("멤버"))
        .andExpect(jsonPath("$.members[1].currentMember").value(true))
        .andExpect(jsonPath("$.members[1].lateCount").value(1))
        .andExpect(jsonPath("$.members[1].absentCount").value(1))
        .andExpect(jsonPath("$.members[1].penaltyCount").value(0))
        .andExpect(jsonPath("$.members[1].chargedAmount").value(9000))
        .andExpect(jsonPath("$.members[1].waivedAmount").value(0))
        .andExpect(jsonPath("$.members[1].paidAmount").value(0))
        .andExpect(jsonPath("$.members[1].balance").value(9000));
  }

  @Test
  @DisplayName("원장 기록이 없는 현재 멤버도 요약에 모든 값 0으로 나온다")
  void summary_memberWithoutLedger_appearsWithZeros() throws Exception {
    // given
    chargeLate(group, member);

    // when, then
    summary(member, group.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members[0].userId").value(owner.getId()))
        .andExpect(jsonPath("$.members[0].currentMember").value(true))
        .andExpect(jsonPath("$.members[0].lateCount").value(0))
        .andExpect(jsonPath("$.members[0].absentCount").value(0))
        .andExpect(jsonPath("$.members[0].penaltyCount").value(0))
        .andExpect(jsonPath("$.members[0].chargedAmount").value(0))
        .andExpect(jsonPath("$.members[0].balance").value(0));
  }

  @Test
  @DisplayName("TEXT 그룹: 지각 2건 + 결석 1건은 벌칙 4회이고 금액은 0이다")
  void summary_text_countsAbsentAsTwoPenalties() throws Exception {
    // given
    MeetingGroup textGroup = saveGroup(FineRule.text("커피 사기"));
    groupMemberRepository.save(GroupMember.owner(textGroup, owner));
    chargeLate(textGroup, owner);
    chargeLate(textGroup, owner);
    chargeAbsent(textGroup, owner);

    // when, then
    summary(owner, textGroup.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fineType").value("TEXT"))
        .andExpect(jsonPath("$.penaltyText").value("커피 사기"))
        .andExpect(jsonPath("$.members", hasSize(1)))
        .andExpect(jsonPath("$.members[0].lateCount").value(2))
        .andExpect(jsonPath("$.members[0].absentCount").value(1))
        .andExpect(jsonPath("$.members[0].penaltyCount").value(4))
        .andExpect(jsonPath("$.members[0].chargedAmount").value(0))
        .andExpect(jsonPath("$.members[0].balance").value(0));
  }

  @Test
  @DisplayName("벌칙 횟수는 그룹의 현재 유형이 아니라 회차 스냅샷으로 센다: MONEY 그룹의 TEXT 회차 결석만 벌칙 2회")
  void summary_penaltyCount_usesMeetingSnapshot() throws Exception {
    // given: MONEY 그룹에서 지각 1건(3,000원) + TEXT 로 복사된 회차의 결석 1건(0원)
    chargeLate(group, member);
    chargeAbsentOnTextSnapshot(member);

    // when, then
    summary(owner, group.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fineType").value("MONEY"))
        .andExpect(jsonPath("$.members[1].lateCount").value(1))
        .andExpect(jsonPath("$.members[1].absentCount").value(1))
        .andExpect(jsonPath("$.members[1].penaltyCount").value(2))
        .andExpect(jsonPath("$.members[1].chargedAmount").value(3000));
  }

  /** 그룹 규칙 수정(Phase 5) 전이라, 회차의 벌금 규칙 스냅샷을 SQL 로 TEXT 로 바꾼 뒤 결석을 부과한다. */
  private Long chargeAbsentOnTextSnapshot(User user) {
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    jdbcTemplate.update(
        "update meetings set fine_type = 'TEXT', fine_amount = 0, penalty_text = '커피 사기'"
            + " where id = ?",
        meeting.getId());
    return transactionTemplate.execute(
        s -> {
          Meeting textMeeting = meetingRepository.findById(meeting.getId()).orElseThrow();
          Attendance attendance = Attendance.ready(textMeeting, user);
          attendance.markLate(LATE_FROM);
          attendance.markAbsent(ABSENT_FROM);
          attendanceRepository.save(attendance);
          return fineLedgerRepository.save(FineLedger.charge(attendance, ABSENT_FROM)).getId();
        });
  }

  @Test
  @DisplayName("잔액은 부과 − 면제 − 납부로 계산한다: 9,000 − 3,000 − 2,000 = 4,000. 면제된 지각은 횟수에서 빠진다")
  void summary_balance_subtractsWaiveAndPayment() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    chargeAbsent(group, member);
    insertLedger("WAIVE", member, 3000, lateId);
    insertLedger("PAYMENT", member, 2000, null);

    // when, then
    summary(owner, group.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members[1].chargedAmount").value(9000))
        .andExpect(jsonPath("$.members[1].waivedAmount").value(3000))
        .andExpect(jsonPath("$.members[1].paidAmount").value(2000))
        .andExpect(jsonPath("$.members[1].balance").value(4000))
        .andExpect(jsonPath("$.members[1].lateCount").value(0))
        .andExpect(jsonPath("$.members[1].absentCount").value(1));
  }

  @Test
  @DisplayName("나간 사용자도 원장 기록이 남아 있으면 현재 멤버 뒤에 currentMember=false 로 나온다")
  void summary_formerMemberWithLedger_appearsAfterCurrentMembers() throws Exception {
    // given
    chargeAbsent(group, member);
    leave(member);

    // when, then
    summary(owner, group.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members", hasSize(2)))
        .andExpect(jsonPath("$.members[0].userId").value(owner.getId()))
        .andExpect(jsonPath("$.members[0].currentMember").value(true))
        .andExpect(jsonPath("$.members[1].userId").value(member.getId()))
        .andExpect(jsonPath("$.members[1].nickname").value("멤버"))
        .andExpect(jsonPath("$.members[1].currentMember").value(false))
        .andExpect(jsonPath("$.members[1].absentCount").value(1))
        .andExpect(jsonPath("$.members[1].balance").value(6000));
  }

  @Test
  @DisplayName("요약의 닉네임·프로필 이미지는 각자 것이다: 현재 멤버와 나간 사용자 모두 (나간 사용자는 원장 쪽에서 읽는다)")
  void summary_profileImages_comeFromEachOwnUser() throws Exception {
    // given: 현재 멤버와 나간 사용자에게 서로 다른 이미지. 나간 사용자의 정보는 멤버 목록이 아니라 원장 집계에서 온다
    User current = saveUser("현재멤버", "https://example.com/current.png");
    groupMemberRepository.save(GroupMember.member(group, current));
    User former = saveUser("나간멤버", "https://example.com/former.png");
    groupMemberRepository.save(GroupMember.member(group, former));
    chargeLate(group, current);
    chargeAbsent(group, former);
    leave(former);

    // when, then: 방장, 멤버, 현재멤버(참여 순) 뒤에 나간 사용자
    summary(owner, group.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members", hasSize(4)))
        .andExpect(jsonPath("$.members[2].userId").value(current.getId()))
        .andExpect(jsonPath("$.members[2].nickname").value("현재멤버"))
        .andExpect(
            jsonPath("$.members[2].profileImageUrl").value("https://example.com/current.png"))
        .andExpect(jsonPath("$.members[3].userId").value(former.getId()))
        .andExpect(jsonPath("$.members[3].currentMember").value(false))
        .andExpect(jsonPath("$.members[3].nickname").value("나간멤버"))
        .andExpect(
            jsonPath("$.members[3].profileImageUrl").value("https://example.com/former.png"));
  }

  @Test
  @DisplayName("같은 사유의 지각 2건 중 1건만 면제하면 지각 1회로 센다: 부과 6,000, 면제 3,000, 잔액 3,000")
  void summary_oneOfTwoLateWaived_countsOneLate() throws Exception {
    // given
    Long firstLate = chargeLate(group, member);
    chargeLate(group, member);
    insertLedger("WAIVE", member, 3000, firstLate);

    // when, then
    summary(owner, group.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members[1].userId").value(member.getId()))
        .andExpect(jsonPath("$.members[1].lateCount").value(1))
        .andExpect(jsonPath("$.members[1].chargedAmount").value(6000))
        .andExpect(jsonPath("$.members[1].waivedAmount").value(3000))
        .andExpect(jsonPath("$.members[1].balance").value(3000));
  }

  @Test
  @DisplayName("현재 멤버는 userId 순이 아니라 참여 순, 나간 사용자는 그 뒤에 원장 기록 순이 아니라 userId 오름차순이다")
  void summary_order_currentByJoinThenFormerByUserId() throws Exception {
    // given: userId 는 formerA < formerB < small < big
    User formerA = saveUser("전멤버A");
    User formerB = saveUser("전멤버B");
    User small = saveUser("작은id");
    User big = saveUser("큰id");
    // 참여 순은 userId 와 반대로: big, small, formerB, formerA
    groupMemberRepository.save(GroupMember.member(group, big));
    groupMemberRepository.save(GroupMember.member(group, small));
    groupMemberRepository.save(GroupMember.member(group, formerB));
    groupMemberRepository.save(GroupMember.member(group, formerA));
    // 원장 기록 순도 userId 와 반대로: formerB 먼저
    chargeLate(group, formerB);
    chargeLate(group, formerA);
    leave(formerB);
    leave(formerA);

    // when, then
    summary(owner, group.getId())
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.members[*].userId")
                .value(
                    contains(
                        owner.getId().intValue(),
                        member.getId().intValue(),
                        big.getId().intValue(),
                        small.getId().intValue(),
                        formerA.getId().intValue(),
                        formerB.getId().intValue())))
        .andExpect(
            jsonPath("$.members[*].currentMember")
                .value(contains(true, true, true, true, false, false)));
  }

  @Test
  @DisplayName("다른 그룹의 원장 기록은 요약에 더하지 않는다")
  void summary_excludesOtherGroups() throws Exception {
    // given
    MeetingGroup other = saveGroup(FineRule.money(5000));
    groupMemberRepository.save(GroupMember.owner(other, member));
    chargeAbsent(other, member);
    chargeLate(group, member);

    // when, then
    summary(owner, group.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members", hasSize(2)))
        .andExpect(jsonPath("$.members[1].lateCount").value(1))
        .andExpect(jsonPath("$.members[1].absentCount").value(0))
        .andExpect(jsonPath("$.members[1].chargedAmount").value(3000));
  }

  @Test
  @DisplayName("요약: 그룹 멤버가 아니면 NOT_GROUP_MEMBER(403)")
  void summary_nonMember_forbidden() throws Exception {
    // given
    User stranger = saveUser("외부인");

    // when, then
    summary(stranger, group.getId())
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
  }

  @Test
  @DisplayName("요약: 나간 멤버는 원장 기록이 있어도 볼 수 없다 NOT_GROUP_MEMBER(403)")
  void summary_formerMember_forbidden() throws Exception {
    // given
    chargeLate(group, member);
    leave(member);

    // when, then
    summary(member, group.getId())
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
  }

  @Test
  @DisplayName("요약: 삭제된 그룹은 GROUP_NOT_FOUND(404)")
  void summary_deletedGroup_notFound() throws Exception {
    // given
    chargeLate(group, member);
    jdbcTemplate.update(
        "update meeting_groups set deleted_at = ? where id = ?",
        Timestamp.from(MutableClockConfig.NOW),
        group.getId());

    // when, then
    summary(owner, group.getId())
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
  }

  @Test
  @DisplayName("요약: 없는 그룹은 GROUP_NOT_FOUND(404)")
  void summary_missingGroup_notFound() throws Exception {
    // given: 만들지 않은 그룹 id
    Long missingGroupId = group.getId() + 1000;

    // when, then
    summary(owner, missingGroupId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
  }

  // ---- 원장 내역 ----

  @Test
  @DisplayName("원장 내역은 최신순(id 내림차순)이고 사유, 금액, 회차, 면제 대상 행을 준다")
  void ledger_newestFirstWithFields() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    Long absentId = chargeAbsent(group, owner);
    Long waiveId = insertLedger("WAIVE", member, 3000, lateId);

    // when, then
    ledger(member, group.getId(), "")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(3)))
        .andExpect(
            jsonPath("$.items[*].id")
                .value(contains(waiveId.intValue(), absentId.intValue(), lateId.intValue())))
        .andExpect(jsonPath("$.items[0].type").value("WAIVE"))
        .andExpect(jsonPath("$.items[0].reason").value(nullValue()))
        .andExpect(jsonPath("$.items[0].amount").value(3000))
        .andExpect(jsonPath("$.items[0].meetingId").value(nullValue()))
        .andExpect(jsonPath("$.items[0].meetingAt").value(nullValue()))
        .andExpect(jsonPath("$.items[0].refLedgerId").value(lateId))
        .andExpect(jsonPath("$.items[1].type").value("CHARGE"))
        .andExpect(jsonPath("$.items[1].reason").value("ABSENT"))
        .andExpect(jsonPath("$.items[1].amount").value(6000))
        .andExpect(jsonPath("$.items[1].userId").value(owner.getId()))
        .andExpect(jsonPath("$.items[1].nickname").value("방장"))
        .andExpect(jsonPath("$.items[1].meetingAt").value("2026-12-04T10:00:00Z"))
        .andExpect(jsonPath("$.items[1].createdAt").value("2026-12-04T11:00:00Z"))
        .andExpect(jsonPath("$.items[2].reason").value("LATE"))
        .andExpect(jsonPath("$.items[2].amount").value(3000))
        .andExpect(jsonPath("$.hasNext").value(false))
        .andExpect(jsonPath("$.nextCursor").value(nullValue()));
  }

  @Test
  @DisplayName("원장 내역 커서: size=2 면 다음 커서를 주고, 그 커서로 요청하면 커서보다 작은 id만 온다")
  void ledger_cursorPagination() throws Exception {
    // given
    Long first = chargeLate(group, member);
    Long second = chargeLate(group, member);
    Long third = chargeLate(group, member);

    // when, then: 첫 페이지
    ledger(member, group.getId(), "?size=2")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[*].id").value(contains(third.intValue(), second.intValue())))
        .andExpect(jsonPath("$.hasNext").value(true))
        .andExpect(jsonPath("$.nextCursor").value(second));

    // 마지막 페이지
    ledger(member, group.getId(), "?size=2&cursor=" + second)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[*].id").value(contains(first.intValue())))
        .andExpect(jsonPath("$.hasNext").value(false))
        .andExpect(jsonPath("$.nextCursor").value(nullValue()));
  }

  @Test
  @DisplayName("원장 내역: 남은 행이 정확히 size 개면 hasNext=false 다")
  void ledger_exactlySizeRows_noNext() throws Exception {
    // given
    chargeLate(group, member);
    chargeLate(group, member);

    // when, then
    ledger(member, group.getId(), "?size=2")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(2)))
        .andExpect(jsonPath("$.hasNext").value(false))
        .andExpect(jsonPath("$.nextCursor").value(nullValue()));
  }

  @Test
  @DisplayName("원장 내역: userId 를 주면 그 사용자의 행만 온다 (나간 사용자도 조회 가능)")
  void ledger_filterByUser() throws Exception {
    // given
    Long memberCharge = chargeLate(group, member);
    chargeAbsent(group, owner);
    leave(member);

    // when, then
    ledger(owner, group.getId(), "?userId=" + member.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[*].id").value(contains(memberCharge.intValue())))
        .andExpect(jsonPath("$.hasNext").value(false));
  }

  @Test
  @DisplayName("원장 내역: 다른 그룹의 행은 오지 않는다")
  void ledger_excludesOtherGroups() throws Exception {
    // given
    MeetingGroup other = saveGroup(FineRule.money(5000));
    groupMemberRepository.save(GroupMember.owner(other, member));
    chargeAbsent(other, member);
    Long mine = chargeLate(group, member);

    // when, then
    ledger(member, group.getId(), "")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[*].id").value(contains(mine.intValue())));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 51})
  @DisplayName("원장 내역: size 가 1~50 밖이면 VALIDATION_FAILED(400)")
  void ledger_sizeOutOfRange_badRequest(int size) throws Exception {
    // when, then
    ledger(member, group.getId(), "?size=" + size)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  @DisplayName("원장 내역: size=1 (하한) 이면 최신 1건과 다음 커서를 준다")
  void ledger_sizeOne_returnsNewestWithNext() throws Exception {
    // given
    chargeLate(group, member);
    Long newest = chargeLate(group, member);

    // when, then
    ledger(member, group.getId(), "?size=1")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[*].id").value(contains(newest.intValue())))
        .andExpect(jsonPath("$.hasNext").value(true))
        .andExpect(jsonPath("$.nextCursor").value(newest));
  }

  @Test
  @DisplayName("원장 내역: size=50 (상한) 은 허용하고 2건이면 전부 준다")
  void ledger_sizeFifty_returnsAll() throws Exception {
    // given
    chargeLate(group, member);
    chargeLate(group, member);

    // when, then
    ledger(member, group.getId(), "?size=50")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(2)))
        .andExpect(jsonPath("$.hasNext").value(false));
  }

  @Test
  @DisplayName("원장 내역: size 를 주지 않으면 20건씩 준다 (21건 중 최신 20건, 다음 커서는 20번째 id)")
  void ledger_withoutSize_defaultsToTwenty() throws Exception {
    // given: PAYMENT 21건 (id 오름차순으로 쌓임)
    List<Long> ids = new ArrayList<>();
    for (int i = 0; i < 21; i++) {
      ids.add(insertLedger("PAYMENT", member, 1000, null));
    }
    Long twentiethNewest = ids.get(1);

    // when, then
    ledger(member, group.getId(), "")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items", hasSize(20)))
        .andExpect(jsonPath("$.items[0].id").value(ids.get(20)))
        .andExpect(jsonPath("$.hasNext").value(true))
        .andExpect(jsonPath("$.nextCursor").value(twentiethNewest));
  }

  @Test
  @DisplayName("원장 내역: CHARGE 항목은 부과한 회차 id 를 주고 refLedgerId 는 null 이다")
  void ledger_chargeItem_hasMeetingIdAndNullRef() throws Exception {
    // given: 원장 행만 하나 먼저 넣어 회차 id 와 원장 id 가 어긋나게 한다 (시퀀스는 테스트 사이에 이어지므로 우연히 같을 수 있음)
    insertLedger("PAYMENT", owner, 1000, null);
    Long chargeId = chargeLate(group, member);
    Long meetingId =
        transactionTemplate.execute(
            s -> fineLedgerRepository.findById(chargeId).orElseThrow().getMeeting().getId());
    assertThat(meetingId).isNotEqualTo(chargeId);

    // when, then
    ledger(member, group.getId(), "")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].id").value(chargeId))
        .andExpect(jsonPath("$.items[0].type").value("CHARGE"))
        .andExpect(jsonPath("$.items[0].meetingId").value(meetingId))
        .andExpect(jsonPath("$.items[0].refLedgerId").value(nullValue()));
  }

  @Test
  @DisplayName("원장 내역: 나간 멤버는 원장 기록이 있어도 볼 수 없다 NOT_GROUP_MEMBER(403)")
  void ledger_formerMember_forbidden() throws Exception {
    // given
    chargeLate(group, member);
    leave(member);

    // when, then
    ledger(member, group.getId(), "")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
  }

  @Test
  @DisplayName("원장 내역: 없는 그룹은 GROUP_NOT_FOUND(404)")
  void ledger_missingGroup_notFound() throws Exception {
    // given: 만들지 않은 그룹 id
    Long missingGroupId = group.getId() + 1000;

    // when, then
    ledger(owner, missingGroupId, "")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
  }

  @Test
  @DisplayName("원장 내역: 그룹 멤버가 아니면 NOT_GROUP_MEMBER(403)")
  void ledger_nonMember_forbidden() throws Exception {
    // given
    User stranger = saveUser("외부인");

    // when, then
    ledger(stranger, group.getId(), "")
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
  }

  @Test
  @DisplayName("원장 내역: 삭제된 그룹은 GROUP_NOT_FOUND(404)")
  void ledger_deletedGroup_notFound() throws Exception {
    // given
    jdbcTemplate.update(
        "update meeting_groups set deleted_at = ? where id = ?",
        Timestamp.from(MutableClockConfig.NOW),
        group.getId());

    // when, then
    ledger(owner, group.getId(), "")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
  }
}
