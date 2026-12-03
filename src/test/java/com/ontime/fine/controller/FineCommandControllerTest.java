package com.ontime.fine.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** 벌금 면제와 납부 기록 통합 테스트. 실제 PostgreSQL. 기대값은 손으로 계산한 상수. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class FineCommandControllerTest {

  private static final String GROUPS = "/api/v1/meeting-groups";

  // 약속 2026-12-04 19:00 KST = 10:00Z, 유예 5분, 결석 판정 60분, 지각비 3,000원 (결석 6,000원)
  private static final LocalDate MEETING_DATE = LocalDate.of(2026, 12, 4);
  private static final Instant MEETING_AT = Instant.parse("2026-12-04T10:00:00Z");
  private static final Instant LATE_FROM = Instant.parse("2026-12-04T10:05:00Z");
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-04T10:10:00Z");
  private static final Instant ABSENT_FROM = Instant.parse("2026-12-04T11:00:00Z");
  // 면제·납부를 기록하는 서버 시각
  private static final Instant RECORDED_AT = Instant.parse("2026-12-05T03:00:00Z");
  private static final double LAT = 37.4979;
  private static final double LNG = 127.0276;

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private ObjectMapper objectMapper;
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
  private User outsider;
  private MeetingGroup group;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    owner = userRepository.save(User.create("방장"));
    member = userRepository.save(User.create("멤버"));
    outsider = userRepository.save(User.create("외부인"));
    group = saveGroup(FineRule.money(3000), owner);
    groupMemberRepository.save(GroupMember.member(group, member));
    clock.setInstant(RECORDED_AT);
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  // ---- 준비 ----

  private MeetingGroup saveGroup(FineRule fineRule, User groupOwner) {
    MeetingGroup saved =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", LAT, LNG),
                MEETING_DATE,
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                fineRule,
                MutableClockConfig.NOW));
    groupMemberRepository.save(GroupMember.owner(saved, groupOwner));
    return saved;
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

  private String bearer(User user) {
    return "Bearer " + jwtProvider.issue(user.getId()).token();
  }

  private ResultActions waive(User requester, Long groupId, Long ledgerId) throws Exception {
    return mockMvc.perform(
        post(GROUPS + "/" + groupId + "/fine-ledger/" + ledgerId + "/waive")
            .header(HttpHeaders.AUTHORIZATION, bearer(requester)));
  }

  private ResultActions pay(User requester, Long groupId, Long userId, Long amount)
      throws Exception {
    Map<String, Object> body = new HashMap<>();
    body.put("userId", userId);
    body.put("amount", amount);
    return mockMvc.perform(
        post(GROUPS + "/" + groupId + "/fine-ledger/payments")
            .header(HttpHeaders.AUTHORIZATION, bearer(requester))
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(body)));
  }

  private ResultActions summary(User requester) throws Exception {
    return mockMvc.perform(
        get(GROUPS + "/" + group.getId() + "/fine-summary")
            .header(HttpHeaders.AUTHORIZATION, bearer(requester)));
  }

  private long ledgerCount() {
    return jdbcTemplate.queryForObject("select count(*) from fine_ledger", Long.class);
  }

  private long balanceOf(User user) {
    return fineLedgerRepository.balanceOf(group.getId(), user.getId());
  }

  private void leave(User user) {
    transactionTemplate.executeWithoutResult(
        s ->
            groupMemberRepository.delete(
                groupMemberRepository
                    .findByGroupIdAndUserId(group.getId(), user.getId())
                    .orElseThrow()));
  }

  // ---- 면제 ----

  @Test
  @DisplayName("방장이 결석을 면제하면 201 WAIVE 행(6,000원, 원래 행·회차 표시)이 추가되고, 요약에서 결석 횟수가 빠지며 잔액이 준다")
  void waive_owner_createdAndExcludedFromCounts() throws Exception {
    // given: 지각 3,000 + 결석 6,000 = 잔액 9,000
    chargeLate(group, member);
    Long absentId = chargeAbsent(group, member);

    // when
    ResultActions result = waive(owner, group.getId(), absentId);

    // then
    result
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.type").value("WAIVE"))
        .andExpect(jsonPath("$.reason").value(nullValue()))
        .andExpect(jsonPath("$.amount").value(6000))
        .andExpect(jsonPath("$.userId").value(member.getId()))
        .andExpect(jsonPath("$.nickname").value("멤버"))
        .andExpect(jsonPath("$.meetingAt").value(MEETING_AT.toString()))
        .andExpect(jsonPath("$.refLedgerId").value(absentId))
        .andExpect(jsonPath("$.createdAt").value(RECORDED_AT.toString()));
    summary(owner)
        .andExpect(jsonPath("$.members[1].lateCount").value(1))
        .andExpect(jsonPath("$.members[1].absentCount").value(0))
        .andExpect(jsonPath("$.members[1].chargedAmount").value(9000))
        .andExpect(jsonPath("$.members[1].waivedAmount").value(6000))
        .andExpect(jsonPath("$.members[1].balance").value(3000));
    assertThat(
            jdbcTemplate.queryForObject(
                "select type from fine_ledger where id = ?", String.class, absentId))
        .isEqualTo("CHARGE");
  }

  @Test
  @DisplayName("벌칙(TEXT) 그룹의 결석을 면제하면 금액 0의 WAIVE가 추가되고 벌칙 횟수가 2회 준다 (지각 1 + 결석 1 → 3회에서 1회)")
  void waive_textGroupAbsent_penaltyCountDecreasesByTwo() throws Exception {
    // given
    User textOwner = userRepository.save(User.create("벌칙방장"));
    MeetingGroup textGroup = saveGroup(FineRule.text("커피 사기"), textOwner);
    groupMemberRepository.save(GroupMember.member(textGroup, member));
    chargeLate(textGroup, member);
    Long absentId = chargeAbsent(textGroup, member);

    // when
    ResultActions result = waive(textOwner, textGroup.getId(), absentId);

    // then
    result.andExpect(status().isCreated()).andExpect(jsonPath("$.amount").value(0));
    mockMvc
        .perform(
            get(GROUPS + "/" + textGroup.getId() + "/fine-summary")
                .header(HttpHeaders.AUTHORIZATION, bearer(textOwner)))
        .andExpect(jsonPath("$.members[1].penaltyCount").value(1))
        .andExpect(jsonPath("$.members[1].absentCount").value(0))
        .andExpect(jsonPath("$.members[1].balance").value(0));
  }

  @Test
  @DisplayName("이미 면제된 CHARGE를 다시 면제하면 409 ALREADY_WAIVED이고 원장이 늘지 않는다")
  void waive_alreadyWaived_conflict() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    chargeAbsent(group, member);
    waive(owner, group.getId(), lateId).andExpect(status().isCreated());

    // when
    ResultActions result = waive(owner, group.getId(), lateId);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ALREADY_WAIVED"))
        .andExpect(jsonPath("$.message").value("이미 면제된 벌금이에요."));
    assertThat(ledgerCount()).isEqualTo(3);
    assertThat(balanceOf(member)).isEqualTo(6000);
  }

  @Test
  @DisplayName("잔액이 면제 금액과 같으면 면제된다: 9,000 부과, 6,000 납부 → 잔액 3,000에서 지각 3,000 면제 → 잔액 0")
  void waive_balanceEqualsAmount_created() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    chargeAbsent(group, member);
    pay(owner, group.getId(), member.getId(), 6000L).andExpect(status().isCreated());

    // when
    ResultActions result = waive(owner, group.getId(), lateId);

    // then
    result.andExpect(status().isCreated());
    assertThat(balanceOf(member)).isZero();
  }

  @Test
  @DisplayName("이미 납부해 잔액이 면제 금액보다 1원이라도 적으면 409 WAIVE_EXCEEDS_BALANCE이고 원장이 늘지 않는다")
  void waive_balanceBelowAmount_conflict() throws Exception {
    // given: 9,000 부과, 6,001 납부 → 잔액 2,999 < 지각 3,000
    Long lateId = chargeLate(group, member);
    chargeAbsent(group, member);
    pay(owner, group.getId(), member.getId(), 6001L).andExpect(status().isCreated());
    long before = ledgerCount();

    // when
    ResultActions result = waive(owner, group.getId(), lateId);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("WAIVE_EXCEEDS_BALANCE"))
        .andExpect(jsonPath("$.message").value("이미 납부한 벌금은 면제할 수 없어요."));
    assertThat(ledgerCount()).isEqualTo(before);
    assertThat(balanceOf(member)).isEqualTo(2999);
  }

  private Long idOf(ResultActions result) throws Exception {
    return objectMapper
        .readTree(result.andReturn().getResponse().getContentAsString())
        .get("id")
        .asLong();
  }

  @Test
  @DisplayName("PAYMENT 행을 면제하면 409 INVALID_STATE이고 원장이 늘지 않는다")
  void waive_paymentRow_invalidState() throws Exception {
    // given: 잔액 9,000 에서 1,000 납부
    chargeLate(group, member);
    chargeAbsent(group, member);
    Long paymentId = idOf(pay(owner, group.getId(), member.getId(), 1000L));
    long before = ledgerCount();

    // when
    ResultActions result = waive(owner, group.getId(), paymentId);

    // then
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(ledgerCount()).isEqualTo(before);
  }

  @Test
  @DisplayName("WAIVE 행을 면제하면 409 INVALID_STATE이고 원장이 늘지 않는다")
  void waive_waiveRow_invalidState() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    chargeAbsent(group, member);
    Long waiveId = idOf(waive(owner, group.getId(), lateId));
    long before = ledgerCount();

    // when
    ResultActions result = waive(owner, group.getId(), waiveId);

    // then
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(ledgerCount()).isEqualTo(before);
  }

  @Test
  @DisplayName("잔액이 0이어도 PAYMENT 행 면제는 잔액보다 상태를 먼저 보고 INVALID_STATE다 (WAIVE_EXCEEDS_BALANCE 아님)")
  void waive_paymentRowWithZeroBalance_invalidStateBeforeBalance() throws Exception {
    // given: 지각 3,000 을 전액 납부 → 잔액 0, PAYMENT 금액 3,000 > 잔액
    chargeLate(group, member);
    Long paymentId = idOf(pay(owner, group.getId(), member.getId(), 3000L));

    // when
    ResultActions result = waive(owner, group.getId(), paymentId);

    // then
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
    assertThat(ledgerCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("없는 원장 행을 면제하면 404 FINE_LEDGER_NOT_FOUND이고 원장이 늘지 않는다")
  void waive_missingLedger_notFound() throws Exception {
    // given
    Long lateId = chargeLate(group, member);

    // when
    ResultActions result = waive(owner, group.getId(), lateId + 1000);

    // then
    result
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FINE_LEDGER_NOT_FOUND"))
        .andExpect(jsonPath("$.message").value("벌금 기록을 찾을 수 없어요."));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("다른 그룹의 원장 행을 면제하면 404 FINE_LEDGER_NOT_FOUND이고 원장이 늘지 않는다")
  void waive_otherGroupLedger_notFound() throws Exception {
    // given: 다른 그룹(방장은 외부인)의 CHARGE
    MeetingGroup otherGroup = saveGroup(FineRule.money(3000), outsider);
    Long otherCharge = chargeLate(otherGroup, outsider);

    // when
    ResultActions result = waive(owner, group.getId(), otherCharge);

    // then
    result
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("FINE_LEDGER_NOT_FOUND"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("이미 면제돼 잔액이 0인 CHARGE를 다시 면제하면 잔액보다 중복을 먼저 보고 ALREADY_WAIVED다")
  void waive_alreadyWaivedWithZeroBalance_alreadyWaivedBeforeBalance() throws Exception {
    // given: 지각 3,000 만 부과하고 면제 → 잔액 0
    Long lateId = chargeLate(group, member);
    waive(owner, group.getId(), lateId).andExpect(status().isCreated());

    // when
    ResultActions result = waive(owner, group.getId(), lateId);

    // then
    result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_WAIVED"));
    assertThat(ledgerCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("면제 잔액 검사는 그 사용자 잔액만 본다: 다른 멤버의 잔액(9,000)이 있어도 본인 잔액 2,999 < 3,000이면 WAIVE_EXCEEDS_BALANCE")
  void waive_otherMemberBalanceDoesNotCover_conflict() throws Exception {
    // given: 멤버 9,000 부과 · 6,001 납부 → 잔액 2,999. 다른 멤버는 9,000
    User other = userRepository.save(User.create("다른멤버"));
    groupMemberRepository.save(GroupMember.member(group, other));
    Long lateId = chargeLate(group, member);
    chargeAbsent(group, member);
    pay(owner, group.getId(), member.getId(), 6001L).andExpect(status().isCreated());
    chargeLate(group, other);
    chargeAbsent(group, other);
    long before = ledgerCount();

    // when
    ResultActions result = waive(owner, group.getId(), lateId);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("WAIVE_EXCEEDS_BALANCE"));
    assertThat(ledgerCount()).isEqualTo(before);
  }

  @Test
  @DisplayName("일반 멤버가 면제하면 403 OWNER_ONLY이고, 자기 벌금이어도 원장이 늘지 않는다")
  void waive_member_ownerOnly() throws Exception {
    // given
    Long lateId = chargeLate(group, member);

    // when
    ResultActions result = waive(member, group.getId(), lateId);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_ONLY"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("일반 멤버가 없는 원장 행을 면제하면 대상보다 권한을 먼저 보고 403 OWNER_ONLY다")
  void waive_memberMissingLedger_ownerOnlyFirst() throws Exception {
    // when
    ResultActions result = waive(member, group.getId(), 999_999L);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_ONLY"));
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("그룹 멤버가 아니면 면제는 403 NOT_GROUP_MEMBER다 (다른 그룹의 방장이어도)")
  void waive_nonMember_forbidden() throws Exception {
    // given
    saveGroup(FineRule.money(3000), outsider);
    Long lateId = chargeLate(group, member);

    // when
    ResultActions result = waive(outsider, group.getId(), lateId);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("삭제된 그룹의 벌금을 면제하면 404 GROUP_NOT_FOUND다")
  void waive_deletedGroup_notFound() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    jdbcTemplate.update(
        "update meeting_groups set deleted_at = now() where id = ?", group.getId());

    // when
    ResultActions result = waive(owner, group.getId(), lateId);

    // then
    result.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("삭제된 그룹에 외부인이 면제를 요청하면 멤버보다 그룹을 먼저 보고 404 GROUP_NOT_FOUND다")
  void waive_deletedGroupByNonMember_groupNotFoundFirst() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    jdbcTemplate.update(
        "update meeting_groups set deleted_at = now() where id = ?", group.getId());

    // when
    ResultActions result = waive(outsider, group.getId(), lateId);

    // then
    result.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("그룹을 나간 사용자의 벌금도 면제할 수 있다")
  void waive_formerMember_created() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    leave(member);

    // when
    ResultActions result = waive(owner, group.getId(), lateId);

    // then
    result.andExpect(status().isCreated());
    assertThat(balanceOf(member)).isZero();
  }

  // ---- 납부 ----

  @Test
  @DisplayName("잔액과 같은 금액을 납부하면 201 PAYMENT 행(회차·원래 행 없음)이 추가되고 잔액이 0이 된다")
  void pay_amountEqualsBalance_createdAndBalanceZero() throws Exception {
    // given: 잔액 9,000
    chargeLate(group, member);
    chargeAbsent(group, member);

    // when
    ResultActions result = pay(owner, group.getId(), member.getId(), 9000L);

    // then
    result
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.type").value("PAYMENT"))
        .andExpect(jsonPath("$.amount").value(9000))
        .andExpect(jsonPath("$.userId").value(member.getId()))
        .andExpect(jsonPath("$.nickname").value("멤버"))
        .andExpect(jsonPath("$.meetingId").value(nullValue()))
        .andExpect(jsonPath("$.refLedgerId").value(nullValue()))
        .andExpect(jsonPath("$.createdAt").value(RECORDED_AT.toString()));
    summary(owner)
        .andExpect(jsonPath("$.members[1].paidAmount").value(9000))
        .andExpect(jsonPath("$.members[1].balance").value(0))
        .andExpect(jsonPath("$.members[1].lateCount").value(1))
        .andExpect(jsonPath("$.members[1].absentCount").value(1));
  }

  @Test
  @DisplayName("일부 납부를 여러 번 할 수 있다: 9,000 중 5,000 → 4,000 → 잔액 0")
  void pay_partialPayments_reduceBalance() throws Exception {
    // given
    chargeLate(group, member);
    chargeAbsent(group, member);

    // when
    pay(owner, group.getId(), member.getId(), 5000L).andExpect(status().isCreated());
    long afterFirst = balanceOf(member);
    pay(owner, group.getId(), member.getId(), 4000L).andExpect(status().isCreated());

    // then
    assertThat(afterFirst).isEqualTo(4000);
    assertThat(balanceOf(member)).isZero();
  }

  @Test
  @DisplayName("잔액보다 1원 많이 납부하면 409 PAYMENT_EXCEEDS_BALANCE이고 원장이 늘지 않는다")
  void pay_amountOverBalance_conflict() throws Exception {
    // given: 잔액 9,000
    chargeLate(group, member);
    chargeAbsent(group, member);

    // when
    ResultActions result = pay(owner, group.getId(), member.getId(), 9001L);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PAYMENT_EXCEEDS_BALANCE"))
        .andExpect(jsonPath("$.message").value("남은 벌금보다 많이 납부할 수 없어요."));
    assertThat(ledgerCount()).isEqualTo(2);
    assertThat(balanceOf(member)).isEqualTo(9000);
  }

  @Test
  @DisplayName("원장 기록이 없는 사용자(잔액 0)는 1원도 납부할 수 없다: 409 PAYMENT_EXCEEDS_BALANCE")
  void pay_userWithoutLedger_conflict() throws Exception {
    // when
    ResultActions result = pay(owner, group.getId(), outsider.getId(), 1L);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PAYMENT_EXCEEDS_BALANCE"));
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("벌칙(TEXT) 그룹은 잔액이 0이라 납부를 기록할 수 없다")
  void pay_textGroup_conflict() throws Exception {
    // given
    User textOwner = userRepository.save(User.create("벌칙방장"));
    MeetingGroup textGroup = saveGroup(FineRule.text("커피 사기"), textOwner);
    groupMemberRepository.save(GroupMember.member(textGroup, member));
    chargeAbsent(textGroup, member);

    // when
    ResultActions result = pay(textOwner, textGroup.getId(), member.getId(), 1L);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PAYMENT_EXCEEDS_BALANCE"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("납부 잔액 검사는 그 사용자 잔액만 본다: 다른 멤버에게 9,000이 있어도 잔액 0인 멤버는 1원도 납부할 수 없다")
  void pay_otherMemberHasBalance_conflict() throws Exception {
    // given: 다른 멤버에게만 9,000 부과
    User other = userRepository.save(User.create("다른멤버"));
    groupMemberRepository.save(GroupMember.member(group, other));
    chargeLate(group, other);
    chargeAbsent(group, other);

    // when
    ResultActions result = pay(owner, group.getId(), member.getId(), 1L);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PAYMENT_EXCEEDS_BALANCE"));
    assertThat(ledgerCount()).isEqualTo(2);
    assertThat(balanceOf(member)).isZero();
  }

  @Test
  @DisplayName("삭제된 그룹에 납부를 기록하면 404 GROUP_NOT_FOUND이고 원장이 늘지 않는다")
  void pay_deletedGroup_notFound() throws Exception {
    // given
    chargeLate(group, member);
    jdbcTemplate.update(
        "update meeting_groups set deleted_at = now() where id = ?", group.getId());

    // when
    ResultActions result = pay(owner, group.getId(), member.getId(), 1000L);

    // then
    result.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("GROUP_NOT_FOUND"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("다른 그룹의 벌금은 이 그룹 잔액에 들어가지 않는다: 다른 그룹에만 부과된 사용자는 이 그룹에 납부할 수 없다")
  void pay_balanceIsPerGroup() throws Exception {
    // given: 다른 그룹에서만 3,000원 부과
    MeetingGroup otherGroup = saveGroup(FineRule.money(3000), outsider);
    groupMemberRepository.save(GroupMember.member(otherGroup, member));
    chargeLate(otherGroup, member);

    // when
    ResultActions result = pay(owner, group.getId(), member.getId(), 1L);

    // then
    result
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PAYMENT_EXCEEDS_BALANCE"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("그룹을 나간 사용자도 잔액이 남아 있으면 납부를 기록할 수 있다")
  void pay_formerMemberWithBalance_created() throws Exception {
    // given
    chargeLate(group, member);
    leave(member);

    // when
    ResultActions result = pay(owner, group.getId(), member.getId(), 3000L);

    // then
    result.andExpect(status().isCreated());
    assertThat(balanceOf(member)).isZero();
  }

  @Test
  @DisplayName("일반 멤버가 납부를 기록하면 잔액을 넘는 금액이어도 권한을 먼저 보고 403 OWNER_ONLY다")
  void pay_member_ownerOnlyFirst() throws Exception {
    // given
    chargeLate(group, member);

    // when
    ResultActions result = pay(member, group.getId(), member.getId(), 999_999L);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OWNER_ONLY"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("그룹 멤버가 아니면 납부 기록은 403 NOT_GROUP_MEMBER다")
  void pay_nonMember_forbidden() throws Exception {
    // given
    chargeLate(group, member);

    // when
    ResultActions result = pay(outsider, group.getId(), member.getId(), 1000L);

    // then
    result.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_GROUP_MEMBER"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  @DisplayName("납부 금액이 1원 미만이면 400 VALIDATION_FAILED다")
  void pay_amountBelowOne_badRequest(long amount) throws Exception {
    // given
    chargeLate(group, member);

    // when
    ResultActions result = pay(owner, group.getId(), member.getId(), amount);

    // then
    result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("userId가 없으면 400 VALIDATION_FAILED다")
  void pay_missingUserId_badRequest() throws Exception {
    // given
    chargeLate(group, member);

    // when
    ResultActions result = pay(owner, group.getId(), null, 1000L);

    // then
    result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("amount가 없으면 400 VALIDATION_FAILED다")
  void pay_missingAmount_badRequest() throws Exception {
    // given
    chargeLate(group, member);

    // when
    ResultActions result = pay(owner, group.getId(), member.getId(), null);

    // then
    result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(ledgerCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("면제와 납부 기록은 원장 내역에 최신순으로 나온다")
  void ledger_showsWaiveAndPaymentLatestFirst() throws Exception {
    // given
    Long lateId = chargeLate(group, member);
    chargeAbsent(group, member);
    waive(owner, group.getId(), lateId).andExpect(status().isCreated());
    pay(owner, group.getId(), member.getId(), 1000L).andExpect(status().isCreated());

    // when
    ResultActions result =
        mockMvc.perform(
            get(GROUPS + "/" + group.getId() + "/fine-ledger")
                .header(HttpHeaders.AUTHORIZATION, bearer(member)));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].type").value("PAYMENT"))
        .andExpect(jsonPath("$.items[1].type").value("WAIVE"))
        .andExpect(jsonPath("$.items[1].refLedgerId").value(lateId));
  }
}
