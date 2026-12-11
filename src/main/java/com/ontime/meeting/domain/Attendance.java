package com.ontime.meeting.domain;

import com.ontime.global.common.BaseTimeEntity;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.user.domain.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 회차별 멤버 참석 상태.
 *
 * <p>상태 전이 검사는 이 엔티티의 메서드가 가진다. 허용되지 않은 전이는 {@code INVALID_STATE} 로 거절한다. 시각은 항상
 * 서버 시각을 받는다. 출발/도착은 버튼 요청이, 지각/결석은 스케줄러가 바꾼다.
 */
@Getter
@Entity
@Table(
    name = "attendances",
    uniqueConstraints =
        @UniqueConstraint(
            name = Attendance.UNIQUE_MEETING_USER,
            columnNames = {"meeting_id", "user_id"}))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Attendance extends BaseTimeEntity {

  /** (meeting_id, user_id) 유니크 제약 이름. 한 회차에 같은 사용자의 참석 행은 하나다. */
  public static final String UNIQUE_MEETING_USER = "uk_attendances_meeting_user";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "meeting_id", nullable = false)
  private Meeting meeting;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false)
  private User user;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private AttendanceStatus status;

  private Instant departedAt;

  private Instant arrivedAt;

  /** 도착 버튼, 지각 스케줄러, 빠지기 승인이 같은 행을 동시에 바꿀 수 있어 낙관적 락을 쓴다. */
  @Version private long version;

  private Attendance(Meeting meeting, User user) {
    this.meeting = meeting;
    this.user = user;
    this.status = AttendanceStatus.READY;
  }

  /** 회차에 멤버를 READY 상태로 등록한다. */
  public static Attendance ready(Meeting meeting, User user) {
    return new Attendance(meeting, user);
  }

  /**
   * 출발: {@code READY → MOVING}, 출발 시각을 기록한다.
   *
   * <p>READY가 아니면 {@code INVALID_STATE}, 약속 3시간 전보다 이르면 {@code MEETING_NOT_OPEN}, 약속시간 + 유예가
   * 지났으면(정각 포함) {@code INVALID_STATE}. 유예가 지난 READY는 지각 스케줄러가 LATE로 바꿀 대상이라, 스케줄러가 아직 돌지
   * 않았더라도 서버 시각만으로 거절한다.
   */
  public void depart(Instant now) {
    if (status != AttendanceStatus.READY) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (!meeting.isButtonOpenAt(now)) {
      throw new BusinessException(ErrorCode.MEETING_NOT_OPEN);
    }
    if (meeting.isDepartClosedAt(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    this.status = AttendanceStatus.MOVING;
    this.departedAt = now;
  }

  /**
   * 도착: 반경 안이면 {@code ARRIVED} 또는 {@code LATE_ARRIVED} 로 바꾸고 도착 시각을 기록한다.
   *
   * <ul>
   *   <li>READY/MOVING이고 약속시간 + 유예 전이면 {@code ARRIVED}
   *   <li>LATE이거나, 유예가 지난 READY/MOVING이면 {@code LATE_ARRIVED}. 유예가 지난 READY/MOVING은 지각 스케줄러가
   *       아직 돌지 않았더라도 LATE로 보고 {@code LATE → LATE_ARRIVED} 로 판정한다. (스케줄러가 먼저 돈 경우와 최종 상태가 같다)
   * </ul>
   *
   * <p>READY/MOVING/LATE가 아니면 {@code INVALID_STATE}, 약속 3시간 전보다 이르면 {@code MEETING_NOT_OPEN}, 결석 판정
   * 시각이 지났으면(정각 포함) 스케줄러가 ABSENT로 바꿀 대상이라 {@code INVALID_STATE}, 반경 밖이면 {@code
   * ARRIVE_TOO_FAR}(메시지에 거리와 반경).
   */
  public void arrive(Instant now, double latitude, double longitude) {
    if (status != AttendanceStatus.READY
        && status != AttendanceStatus.MOVING
        && status != AttendanceStatus.LATE) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (!meeting.isButtonOpenAt(now)) {
      throw new BusinessException(ErrorCode.MEETING_NOT_OPEN);
    }
    if (meeting.isAbsentAt(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    double distance = meeting.distanceFromPlaceMeters(latitude, longitude);
    if (!meeting.isWithinArrivalRadius(distance)) {
      throw new BusinessException(ErrorCode.ARRIVE_TOO_FAR, tooFarMessage(distance));
    }
    boolean late = status == AttendanceStatus.LATE || meeting.isLateAt(now);
    this.status = late ? AttendanceStatus.LATE_ARRIVED : AttendanceStatus.ARRIVED;
    this.arrivedAt = now;
  }

  /** 반경 밖 안내. 예: "약속 장소에서 320m 떨어져 있어요. 100m 안에서 눌러 주세요." (거리 표시 규칙은 {@link DistanceText}) */
  private String tooFarMessage(double distanceMeters) {
    return "약속 장소에서 "
        + DistanceText.of(distanceMeters)
        + " 떨어져 있어요. "
        + meeting.getArrivalRule().getArrivalRadiusM()
        + "m 안에서 눌러 주세요.";
  }

  /**
   * 빠지기: {@code READY → EXCUSED}. 방장이 빠지기 신청을 승인할 때 부른다. 빠진 행은 지각/결석 판정과 벌금 부과에서 빠진다.
   *
   * <p>READY가 아니면 {@code INVALID_STATE}, 빠지기 마감(약속 24시간 전)이 지났으면(정각 포함) {@code
   * EXCUSE_DEADLINE_PASSED}.
   */
  public void excuse(Instant now) {
    if (status != AttendanceStatus.READY) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (meeting.isExcuseClosedAt(now)) {
      throw new BusinessException(ErrorCode.EXCUSE_DEADLINE_PASSED);
    }
    this.status = AttendanceStatus.EXCUSED;
  }

  /**
   * 지각: {@code READY/MOVING → LATE}. 스케줄러가 약속시간 + 유예 정각부터 호출한다. 출발/도착 시각은 바꾸지 않는다.
   *
   * <p>READY/MOVING이 아니거나 유예 끝 전이면 {@code INVALID_STATE}.
   */
  public void markLate(Instant now) {
    if (status != AttendanceStatus.READY && status != AttendanceStatus.MOVING) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (!meeting.isLateAt(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    this.status = AttendanceStatus.LATE;
  }

  /**
   * 결석: {@code LATE → ABSENT}. 스케줄러가 약속시간 + absent_after_minutes 정각부터 호출한다. 출발 시각은 바꾸지 않는다.
   *
   * <p>LATE가 아니거나 결석 시각 전이면 {@code INVALID_STATE}.
   */
  public void markAbsent(Instant now) {
    if (status != AttendanceStatus.LATE) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    if (!meeting.isAbsentAt(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    this.status = AttendanceStatus.ABSENT;
  }

  /**
   * 스케줄러가 서버 시각 {@code now} 의 기준으로 이 행을 진행시킨다.
   *
   * <ul>
   *   <li>유예 끝 정각부터 READY/MOVING이면 LATE
   *   <li>결석 시각 정각부터 LATE면 ABSENT. READY/MOVING은 한 번의 호출에서 LATE를 거쳐 ABSENT가 된다.
   * </ul>
   *
   * <p>경계 전이거나 이미 끝난 상태(ARRIVED, LATE_ARRIVED, ABSENT, EXCUSED)면 아무것도 바꾸지 않는다.
   */
  public void applyDeadlines(Instant now) {
    if ((status == AttendanceStatus.READY || status == AttendanceStatus.MOVING)
        && meeting.isLateAt(now)) {
      markLate(now);
    }
    if (status == AttendanceStatus.LATE && meeting.isAbsentAt(now)) {
      markAbsent(now);
    }
  }
}
