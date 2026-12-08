package com.ontime.meeting.domain;

import com.ontime.global.common.BaseTimeEntity;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * 미리 빠지기 신청. 멤버가 신청하고 방장이 승인하면 참석 행이 {@code READY → EXCUSED} 가 된다.
 *
 * <ul>
 *   <li>신청·승인·거절·취소는 모두 빠지기 마감(약속 24시간 전) 정각 전까지만 할 수 있다. ({@link Meeting#isExcuseClosedAt})
 *   <li>마감까지 처리되지 않은 신청은 {@code PENDING} 으로 남고, 응답에서 {@code EXPIRED} 로 보여준다. ({@link #stateAt})
 *   <li>참석 행당 {@code PENDING} 신청은 하나다. 부분 유니크 인덱스 {@value #UNIQUE_PENDING_PER_ATTENDANCE} 가 막는다.
 *       ({@code db/migration/V1__init_schema.sql}) 거절·취소된 신청은 남기고 다시 신청할 수 있다.
 *   <li>그룹을 나가 시작 전 회차의 참석 행이 지워지면 신청도 DB가 함께 지운다({@code ON DELETE CASCADE}). 참석 행 삭제는
 *       벌크 JPQL이라 JPA cascade가 동작하지 않기 때문이다.
 *   <li>승인·거절·취소가 동시에 오면 {@code @Version} 으로 하나만 성공한다.
 * </ul>
 */
@Getter
@Entity
@Table(
    name = "excuse_requests",
    // 참석 행 삭제(그룹 나가기)의 CASCADE와 참석 행별 신청 조회용. 부분 유니크 인덱스는 PENDING 행만 담는다.
    indexes = @Index(name = "idx_excuse_requests_attendance", columnList = "attendance_id"),
    check =
        // 처리한 시각은 처리된 신청에만 있다.
        @CheckConstraint(
            name = "chk_excuse_requests_decided",
            constraint =
                "(status = 'PENDING' and decided_at is null)"
                    + " or (status <> 'PENDING' and decided_at is not null)"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ExcuseRequest extends BaseTimeEntity {

  /** 참석 행당 PENDING 신청 1개를 보장하는 부분 유니크 인덱스 이름. ({@code db/migration/V1__init_schema.sql}) */
  public static final String UNIQUE_PENDING_PER_ATTENDANCE = "uk_excuse_requests_pending_attendance";

  /** 참석 행 FK 이름. 신청 저장 중 참석 행이 지워지면(그룹 나가기) 이 제약 위반이 난다. */
  public static final String FK_ATTENDANCE = "fk_excuse_requests_attendance";

  /** 사유 최대 길이. */
  public static final int REASON_MAX_LENGTH = 100;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(
      name = "attendance_id",
      nullable = false,
      updatable = false,
      foreignKey = @ForeignKey(name = FK_ATTENDANCE))
  @OnDelete(action = OnDeleteAction.CASCADE)
  private Attendance attendance;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private ExcuseRequestStatus status;

  @Column(length = REASON_MAX_LENGTH, updatable = false)
  private String reason;

  /** 승인·거절·취소한 서버 시각. PENDING이면 null. */
  private Instant decidedAt;

  @Version private long version;

  private ExcuseRequest(Attendance attendance, String reason) {
    this.attendance = attendance;
    this.reason = reason;
    this.status = ExcuseRequestStatus.PENDING;
  }

  /**
   * 빠지기를 신청한다. 사유는 앞뒤 공백을 지우고, 비었으면 저장하지 않는다(null).
   *
   * <p>참석 행이 READY가 아니면 {@code INVALID_STATE}, 빠지기 마감이 지났으면(정각 포함) {@code EXCUSE_DEADLINE_PASSED}.
   * 이미 PENDING 신청이 있는지는 서비스와 부분 유니크 인덱스가 검사한다.
   */
  public static ExcuseRequest request(Attendance attendance, String reason, Instant now) {
    if (attendance.getStatus() != AttendanceStatus.READY) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (attendance.getMeeting().isExcuseClosedAt(now)) {
      throw new BusinessException(ErrorCode.EXCUSE_DEADLINE_PASSED);
    }
    String trimmed = reason == null ? null : reason.strip();
    return new ExcuseRequest(attendance, trimmed == null || trimmed.isEmpty() ? null : trimmed);
  }

  /**
   * 승인: {@code PENDING → APPROVED}, 참석 행 {@code READY → EXCUSED}. 둘은 같은 트랜잭션에서 바뀐다.
   *
   * <p>PENDING이 아니면 {@code INVALID_STATE}, 마감이 지났으면 {@code EXCUSE_DEADLINE_PASSED}, 참석 행이 READY가
   * 아니면 {@code INVALID_STATE}. 거절되면 신청도 참석 행도 바뀌지 않는다.
   */
  public void approve(Instant now) {
    validateDecidableAt(now);
    attendance.excuse(now);
    decide(ExcuseRequestStatus.APPROVED, now);
  }

  /** 거절: {@code PENDING → REJECTED}. 참석 행은 READY 그대로다. 검사는 {@link #approve} 와 같다(참석 행 검사 제외). */
  public void reject(Instant now) {
    validateDecidableAt(now);
    decide(ExcuseRequestStatus.REJECTED, now);
  }

  /** 신청자 취소: {@code PENDING → CANCELED}. 검사는 {@link #reject} 와 같다. */
  public void cancel(Instant now) {
    validateDecidableAt(now);
    decide(ExcuseRequestStatus.CANCELED, now);
  }

  /** 서버 시각 {@code now} 에 보여줄 상태. PENDING이고 마감이 지났으면(정각 포함) EXPIRED. */
  public ExcuseRequestState stateAt(Instant now) {
    return stateOf(status, attendance.getMeeting().isExcuseClosedAt(now));
  }

  /** 저장 상태와 마감 경과 여부로 보여줄 상태를 정한다. */
  private static ExcuseRequestState stateOf(ExcuseRequestStatus status, boolean excuseClosed) {
    return switch (status) {
      case PENDING -> excuseClosed ? ExcuseRequestState.EXPIRED : ExcuseRequestState.PENDING;
      case APPROVED -> ExcuseRequestState.APPROVED;
      case REJECTED -> ExcuseRequestState.REJECTED;
      case CANCELED -> ExcuseRequestState.CANCELED;
    };
  }

  private void validateDecidableAt(Instant now) {
    if (status != ExcuseRequestStatus.PENDING) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (attendance.getMeeting().isExcuseClosedAt(now)) {
      throw new BusinessException(ErrorCode.EXCUSE_DEADLINE_PASSED);
    }
  }

  private void decide(ExcuseRequestStatus decided, Instant now) {
    this.status = decided;
    this.decidedAt = now;
  }
}
