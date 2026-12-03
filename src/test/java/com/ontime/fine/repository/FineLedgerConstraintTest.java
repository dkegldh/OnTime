package com.ontime.fine.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.TestcontainersConfiguration;
import com.ontime.fine.domain.ChargeReason;
import com.ontime.fine.domain.FineLedger;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.repository.MeetingGroupRepository;
import com.ontime.meeting.domain.Attendance;
import com.ontime.meeting.domain.Meeting;
import com.ontime.meeting.repository.AttendanceRepository;
import com.ontime.meeting.repository.MeetingRepository;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import org.hibernate.annotations.Immutable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.repository.CrudRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 원장의 DB 제약(부분 유니크 인덱스, CHECK)과 append-only 를 실제 PostgreSQL 로 검증한다. 애플리케이션 검사를 거치지 않는
 * 경로(직접 저장, SQL)로도 막히는지 본다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class FineLedgerConstraintTest {

  // 약속 2026-12-31 19:00 KST = 10:00Z, 유예 5분. 10:10Z 도착은 지각 도착이다.
  private static final Instant ARRIVED_LATE_AT = Instant.parse("2026-12-31T10:10:00Z");
  private static final Instant CHARGED_AT = Instant.parse("2026-12-31T10:11:00Z");

  @Autowired private FineLedgerRepository fineLedgerRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private MeetingGroupRepository meetingGroupRepository;
  @Autowired private MeetingRepository meetingRepository;
  @Autowired private AttendanceRepository attendanceRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlatformTransactionManager transactionManager;

  private Attendance attendance;

  @BeforeEach
  void setUp() {
    User user = userRepository.save(User.create("멤버"));
    MeetingGroup group =
        meetingGroupRepository.save(
            MeetingGroup.createOneTime(
                "금요일 모임",
                Place.of("강남역", 37.4979, 127.0276),
                LocalDate.of(2026, 12, 31),
                LocalTime.of(19, 0),
                ArrivalRule.of(5, 60, 200),
                FineRule.money(3000),
                MutableClockConfig.NOW));
    Meeting meeting = meetingRepository.save(Meeting.oneTimeOf(group));
    Attendance lateArrived = Attendance.ready(meeting, user);
    lateArrived.arrive(ARRIVED_LATE_AT, 37.4979, 127.0276);
    attendance = attendanceRepository.save(lateArrived);
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  private FineLedger saveCharge() {
    return fineLedgerRepository.save(FineLedger.charge(attendance, CHARGED_AT));
  }

  private long ledgerCount() {
    return jdbcTemplate.queryForObject("select count(*) from fine_ledger", Long.class);
  }

  /** 참석 행의 그룹/회차/사용자로 원장 행을 SQL 로 직접 넣는다. (애플리케이션 검사를 거치지 않는 경로) */
  private void insertRaw(
      String type, String reason, long amount, boolean withMeeting, boolean withAttendance) {
    insertRaw(type, reason, amount, withMeeting, withAttendance, null);
  }

  /** {@code refLedgerId} 까지 넣는다. WAIVE 는 면제하는 CHARGE 를 가리켜야 한다({@code chk_fine_ledger_ref}). */
  private void insertRaw(
      String type,
      String reason,
      long amount,
      boolean withMeeting,
      boolean withAttendance,
      Long refLedgerId) {
    jdbcTemplate.update(
        "insert into fine_ledger"
            + " (group_id, meeting_id, attendance_id, user_id, type, reason, amount, ref_ledger_id,"
            + " created_at)"
            + " values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        attendance.getMeeting().getGroup().getId(),
        withMeeting ? attendance.getMeeting().getId() : null,
        withAttendance ? attendance.getId() : null,
        attendance.getUser().getId(),
        type,
        reason,
        amount,
        refLedgerId,
        Timestamp.from(CHARGED_AT));
  }

  // ---- 부분 유니크 인덱스 ----

  @Test
  @DisplayName("같은 참석 행에 CHARGE를 두 번 저장하면 부분 유니크 인덱스가 막고 원장에는 1행만 남는다")
  void save_secondChargeForSameAttendance_rejectedByPartialUniqueIndex() {
    // given
    saveCharge();

    // when & then
    assertThatThrownBy(this::saveCharge)
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining(FineLedger.UNIQUE_CHARGE_PER_ATTENDANCE);
    assertThat(ledgerCount()).isEqualTo(1L);
  }

  @Test
  @DisplayName("사유가 달라도 같은 참석 행의 두 번째 CHARGE는 거절된다: 지각비 뒤 결석비를 SQL로 넣어도 1행만 남는다")
  void insert_absentChargeAfterLateChargeSameAttendance_rejected() {
    // given
    saveCharge();

    // when & then
    assertThatThrownBy(() -> insertRaw("CHARGE", "ABSENT", 6000, true, true))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining(FineLedger.UNIQUE_CHARGE_PER_ATTENDANCE);
    assertThat(ledgerCount()).isEqualTo(1L);
  }

  @Test
  @DisplayName("유니크 인덱스는 CHARGE에만 걸린다: 같은 참석 행을 가리키는 WAIVE는 CHARGE와 함께 저장된다")
  void insert_waiveForChargedAttendance_allowedByPartialIndex() {
    // given
    FineLedger charge = saveCharge();

    // when: 같은 참석 행을 가리키는 WAIVE (면제하는 CHARGE 를 가리킨다)
    insertRaw("WAIVE", null, 3000, true, true, charge.getId());

    // then
    assertThat(ledgerCount()).isEqualTo(2L);
  }

  @Test
  @DisplayName("부분 유니크 인덱스는 attendance_id 에 type = 'CHARGE' 조건으로 만들어진다")
  void partialUniqueIndex_definedWithChargePredicate() {
    // when
    String indexDef =
        jdbcTemplate.queryForObject(
            "select indexdef from pg_indexes where indexname = ?",
            String.class,
            FineLedger.UNIQUE_CHARGE_PER_ATTENDANCE);

    // then
    assertThat(indexDef)
        .startsWith("CREATE UNIQUE INDEX")
        .contains("(attendance_id)")
        .contains("WHERE")
        .contains("'CHARGE'");
  }

  @Test
  @DisplayName("같은 CHARGE를 가리키는 WAIVE를 두 번 넣으면 부분 유니크 인덱스가 거절하고 1행만 남는다")
  void insert_secondWaiveForSameCharge_rejectedByPartialUniqueIndex() {
    // given
    FineLedger charge = saveCharge();
    insertRaw("WAIVE", null, 3000, true, true, charge.getId());

    // when & then
    assertThatThrownBy(() -> insertRaw("WAIVE", null, 3000, true, true, charge.getId()))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining(FineLedger.UNIQUE_WAIVE_PER_CHARGE);
    assertThat(ledgerCount()).isEqualTo(2L);
  }

  @Test
  @DisplayName("면제 부분 유니크 인덱스는 ref_ledger_id 에 type = 'WAIVE' 조건으로 만들어진다")
  void waiveUniqueIndex_definedWithWaivePredicate() {
    // when
    String indexDef =
        jdbcTemplate.queryForObject(
            "select indexdef from pg_indexes where indexname = ?",
            String.class,
            FineLedger.UNIQUE_WAIVE_PER_CHARGE);

    // then
    assertThat(indexDef)
        .startsWith("CREATE UNIQUE INDEX")
        .contains("(ref_ledger_id)")
        .contains("WHERE")
        .contains("'WAIVE'");
  }

  @Test
  @DisplayName("원래 행(ref_ledger_id)이 없는 WAIVE는 CHECK 제약으로 거절된다")
  void insert_waiveWithoutRef_rejected() {
    // when & then
    assertThatThrownBy(() -> insertRaw("WAIVE", null, 3000, true, true, null))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_ref");
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("원래 행을 가리키는 PAYMENT는 CHECK 제약으로 거절된다 (ref 는 WAIVE 만)")
  void insert_paymentWithRef_rejected() {
    // given
    FineLedger charge = saveCharge();

    // when & then
    assertThatThrownBy(() -> insertRaw("PAYMENT", null, 1000, false, false, charge.getId()))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_ref");
    assertThat(ledgerCount()).isEqualTo(1L);
  }

  @Test
  @DisplayName("원래 행을 가리키는 CHARGE는 CHECK 제약으로 거절된다 (ref 는 WAIVE 만)")
  void insert_chargeWithRef_rejected() {
    // given
    FineLedger charge = saveCharge();

    // when & then: 유니크 인덱스보다 CHECK 가 먼저 검사된다
    assertThatThrownBy(() -> insertRaw("CHARGE", "LATE", 3000, true, true, charge.getId()))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_ref");
    assertThat(ledgerCount()).isEqualTo(1L);
  }

  @Test
  @DisplayName("0원 PAYMENT는 CHECK 제약으로 거절되고, 1원 PAYMENT는 저장된다")
  void insert_zeroPayment_rejectedButOneWonAllowed() {
    // when & then
    assertThatThrownBy(() -> insertRaw("PAYMENT", null, 0, false, false))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_payment_amount");
    insertRaw("PAYMENT", null, 1, false, false);
    assertThat(ledgerCount()).isEqualTo(1L);
  }

  // ---- CHECK ----

  @Test
  @DisplayName("사유 없는 CHARGE는 CHECK 제약으로 거절된다")
  void insert_chargeWithoutReason_rejected() {
    // when & then
    assertThatThrownBy(() -> insertRaw("CHARGE", null, 3000, true, true))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_charge");
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("참석 행 없는 CHARGE는 CHECK 제약으로 거절된다 (유니크 인덱스를 피하는 NULL 방지)")
  void insert_chargeWithoutAttendance_rejected() {
    // when & then
    assertThatThrownBy(() -> insertRaw("CHARGE", "LATE", 3000, true, false))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_charge");
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("회차 없는 CHARGE는 CHECK 제약으로 거절된다")
  void insert_chargeWithoutMeeting_rejected() {
    // when & then
    assertThatThrownBy(() -> insertRaw("CHARGE", "LATE", 3000, false, true))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_charge");
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("CHARGE가 아닌 행에 사유가 있으면 CHECK 제약으로 거절된다")
  void insert_nonChargeWithReason_rejected() {
    // when & then
    assertThatThrownBy(() -> insertRaw("PAYMENT", "LATE", 3000, false, false))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_charge");
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("금액이 음수(-1원)면 CHECK 제약으로 거절된다")
  void insert_negativeAmount_rejectedByCheck() {
    // when & then
    assertThatThrownBy(() -> insertRaw("CHARGE", "LATE", -1, true, true))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("chk_fine_ledger_amount");
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("금액 0원은 저장된다 (벌칙 그룹)")
  void insert_zeroAmount_saved() {
    // when
    insertRaw("CHARGE", "LATE", 0, true, true);

    // then
    assertThat(ledgerCount()).isEqualTo(1L);
  }

  @Test
  @DisplayName("정의되지 않은 유형은 type CHECK 제약으로 거절된다")
  void insert_unknownType_rejected() {
    // when & then
    assertThatThrownBy(() -> insertRaw("BONUS", null, 3000, true, true))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("fine_ledger_type_check");
    assertThat(ledgerCount()).isZero();
  }

  @Test
  @DisplayName("정의되지 않은 사유는 reason CHECK 제약으로 거절된다")
  void insert_unknownReason_rejected() {
    // when & then
    assertThatThrownBy(() -> insertRaw("CHARGE", "EARLY", 3000, true, true))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("fine_ledger_reason_check");
    assertThat(ledgerCount()).isZero();
  }

  // ---- append-only ----

  @Test
  @DisplayName("관리 중인 원장 엔티티의 필드를 바꿔도 커밋 때 UPDATE가 나가지 않는다 (@Immutable)")
  void dirtyChecking_fieldChanged_noUpdate() {
    // given
    Long id = saveCharge().getId();

    // when: 트랜잭션 안에서 읽은 엔티티의 금액과 사유를 바꾼 뒤 커밋
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              FineLedger loaded = fineLedgerRepository.findById(id).orElseThrow();
              ReflectionTestUtils.setField(loaded, "amount", 0L);
              ReflectionTestUtils.setField(loaded, "reason", ChargeReason.ABSENT);
            });

    // then
    assertThat(
            jdbcTemplate.queryForObject(
                "select amount from fine_ledger where id = ?", Long.class, id))
        .isEqualTo(3000L);
    assertThat(
            jdbcTemplate.queryForObject(
                "select reason from fine_ledger where id = ?", String.class, id))
        .isEqualTo("LATE");
  }

  @Test
  @DisplayName("원장 repository는 CrudRepository가 아니고, 삭제 메서드와 @Modifying 쿼리가 없다 (append-only)")
  void repository_hasNoDeleteOrModifyingMethods() {
    // when
    Method[] methods = FineLedgerRepository.class.getMethods();

    // then
    assertThat(CrudRepository.class.isAssignableFrom(FineLedgerRepository.class)).isFalse();
    assertThat(Arrays.stream(methods).map(Method::getName))
        .noneMatch(name -> name.startsWith("delete") || name.startsWith("remove"));
    assertThat(methods).noneMatch(method -> method.isAnnotationPresent(Modifying.class));
  }

  @Test
  @DisplayName("원장 엔티티는 @Immutable이고 모든 컬럼·조인 컬럼이 updatable=false다 (UPDATE 차단을 두 겹으로)")
  void entity_immutableAndAllColumnsNotUpdatable() {
    // when
    Field[] fields =
        Arrays.stream(FineLedger.class.getDeclaredFields())
            .filter(field -> !Modifier.isStatic(field.getModifiers()))
            .filter(field -> !field.isAnnotationPresent(Id.class))
            .toArray(Field[]::new);

    // then
    assertThat(FineLedger.class.isAnnotationPresent(Immutable.class)).isTrue();
    assertThat(fields).isNotEmpty();
    for (Field field : fields) {
      Column column = field.getAnnotation(Column.class);
      JoinColumn joinColumn = field.getAnnotation(JoinColumn.class);
      assertThat(column != null || joinColumn != null)
          .as("%s 에 @Column 또는 @JoinColumn 이 있어야 updatable 을 확인할 수 있다", field.getName())
          .isTrue();
      boolean updatable = column != null ? column.updatable() : joinColumn.updatable();
      assertThat(updatable).as("%s.updatable", field.getName()).isFalse();
    }
  }
}
