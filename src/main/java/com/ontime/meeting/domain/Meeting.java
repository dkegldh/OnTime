package com.ontime.meeting.domain;

import com.ontime.global.common.BaseTimeEntity;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.GroupType;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 약속 한 번(회차).
 *
 * <p>만들 때 그룹의 장소, 지각/결석 규칙, 벌금 규칙을 복사(스냅샷)해 둔다. 그룹 규칙이 나중에 바뀌어도 이미 시작한 회차의 판정
 * 기준은 바뀌지 않는다.
 *
 * <p>상태는 지각/결석 스케줄러가 바꾼다: 약속 시각 정각부터 {@code SCHEDULED → ONGOING}, 결석 시각 정각부터 {@code ONGOING →
 * CLOSED}.
 */
@Getter
@Entity
@Table(
    name = "meetings",
    indexes = {
      // 그룹의 회차 목록(group_id 조건, id 오름차순)용.
      @Index(name = "idx_meetings_group_id", columnList = "group_id, id"),
      // 지각/결석 스케줄러의 처리 대상 회차(status 조건, meeting_at 범위)용.
      @Index(name = "idx_meetings_status_meeting_at", columnList = "status, meeting_at")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Meeting extends BaseTimeEntity {

  /** 출발/도착 버튼은 약속 이 시간 전부터 누를 수 있다. */
  public static final Duration BUTTON_OPEN_BEFORE = Duration.ofHours(3);

  /** 빠지기 신청·승인·거절·취소는 약속 이 시간 전 정각 전까지만 할 수 있다. */
  public static final Duration EXCUSE_DEADLINE_BEFORE = Duration.ofHours(24);

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "group_id", nullable = false)
  private MeetingGroup group;

  /** 약속 일시. 지각 판정의 기준이다. */
  @Column(nullable = false)
  private Instant meetingAt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private MeetingStatus status;

  @Embedded private Place place;

  @Embedded private ArrivalRule arrivalRule;

  @Embedded private FineRule fineRule;

  private Meeting(MeetingGroup group, Instant meetingAt) {
    this.group = group;
    this.meetingAt = meetingAt;
    this.status = MeetingStatus.SCHEDULED;
    this.place = group.getPlace().copy();
    this.arrivalRule = group.getArrivalRule().copy();
    this.fineRule = group.getFineRule().copy();
  }

  /** 일회성 그룹의 유일한 회차를 만든다. 그룹의 약속 일시와 규칙을 복사한다. */
  public static Meeting oneTimeOf(MeetingGroup group) {
    return new Meeting(group, group.oneTimeMeetingAt());
  }

  /** 정기 모임의 한 회차를 만든다. 약속 일시는 {@link MeetingGroup#recurringMeetingTimesAfter} 의 값이고, 규칙은 그룹에서 복사한다. */
  public static Meeting recurringOf(MeetingGroup group, Instant meetingAt) {
    if (group.getType() != GroupType.RECURRING) {
      throw new IllegalStateException("정기 모임이 아닌 그룹에 정기 회차를 만들 수 없습니다: " + group.getType());
    }
    return new Meeting(group, meetingAt);
  }

  /** 출발/도착 버튼을 누를 수 있는 시각인지. 약속 3시간 전 정각부터 열린다. */
  public boolean isButtonOpenAt(Instant now) {
    return !now.isBefore(meetingAt.minus(BUTTON_OPEN_BEFORE));
  }

  /** 빠지기 마감 시각: 약속 24시간 전. 이 시각 정각부터 빠지기 신청·승인·거절·취소를 받지 않는다. */
  public Instant excuseDeadline() {
    return meetingAt.minus(EXCUSE_DEADLINE_BEFORE);
  }

  /**
   * 빠지기 마감이 지났는지. 마감(약속 24시간 전) 정각부터 지난 것이다.
   *
   * <p>조회 쿼리는 같은 판정을 {@link #excuseClosedMeetingAtOrBefore} 로 바꿔 쓴다. 둘은 반드시 같은 경계여야 한다.
   */
  public boolean isExcuseClosedAt(Instant now) {
    return !now.isBefore(excuseDeadline());
  }

  /**
   * 서버 시각 {@code now} 에 빠지기 마감이 지난 회차의 약속 시각 상한. {@code meeting_at <= 이 값} 이면 마감이 지났다.
   *
   * <p>{@code !now.isBefore(meetingAt − 24h)} ⇔ {@code meetingAt <= now + 24h} 이므로 {@link #isExcuseClosedAt}
   * 과 같은 경계다. 마감 판정을 SQL 조건으로 옮길 때 이 값을 파라미터로 넘겨, 규칙이 두 곳에 생기지 않게 한다.
   */
  public static Instant excuseClosedMeetingAtOrBefore(Instant now) {
    return now.plus(EXCUSE_DEADLINE_BEFORE);
  }

  /** 약속시간 + 유예시간. 회차에 복사된 유예시간을 쓴다. */
  private Instant graceEndsAt() {
    return meetingAt.plus(Duration.ofMinutes(arrivalRule.getGraceMinutes()));
  }

  /**
   * 출발 버튼이 닫혔는지. 약속시간 + 유예 정각부터 닫힌다.
   *
   * <p>출발 전용 경계다. 지금은 {@link #isLateAt} 과 같은 시각이지만, 출발 마감과 지각 판정은 따로 바뀔 수 있어 메서드를
   * 나눠 둔다.
   */
  public boolean isDepartClosedAt(Instant now) {
    return !now.isBefore(graceEndsAt());
  }

  /** 지각 판정. 약속시간 + 유예 정각부터 지각이다. (스케줄러 실행 여부와 관계없이 서버 시각만으로 판단) */
  public boolean isLateAt(Instant now) {
    return !now.isBefore(graceEndsAt());
  }

  /** 결석 판정. 약속시간 + absent_after_minutes 정각부터 결석이고, 그 뒤에는 도착을 받지 않는다. */
  public boolean isAbsentAt(Instant now) {
    return !now.isBefore(meetingAt.plus(Duration.ofMinutes(arrivalRule.getAbsentAfterMinutes())));
  }

  /** 위치에서 약속 장소(회차 스냅샷)까지의 거리(m). 하버사인 공식. */
  public double distanceFromPlaceMeters(double latitude, double longitude) {
    return GeoDistance.meters(place.getLatitude(), place.getLongitude(), latitude, longitude);
  }

  /** 약속 장소까지의 거리가 도착 인정 반경(회차 스냅샷) 안인지. 반경과 같은 거리는 안으로 본다. */
  public boolean isWithinArrivalRadius(double distanceMeters) {
    return distanceMeters <= arrivalRule.getArrivalRadiusM();
  }

  /** 회차가 시작했는지. 약속 시각 정각부터 시작이다. ("시작 전 회차" 조회 조건 {@code meeting_at > now} 와 맞물린다) */
  public boolean hasStartedAt(Instant now) {
    return !now.isBefore(meetingAt);
  }

  /**
   * 회차 시작: {@code SCHEDULED → ONGOING}. 지각/결석 스케줄러가 약속 시각 정각부터 호출한다.
   *
   * <p>SCHEDULED가 아니거나 약속 시각 전이면 {@code INVALID_STATE}.
   */
  public void start(Instant now) {
    if (status != MeetingStatus.SCHEDULED || !hasStartedAt(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    this.status = MeetingStatus.ONGOING;
  }

  /**
   * 회차 종료: {@code ONGOING → CLOSED}. 지각/결석 스케줄러가 결석 시각 정각부터, 남은 참석 행을 ABSENT로 바꾼 뒤 같은
   * 트랜잭션에서 호출한다.
   *
   * <p>ONGOING이 아니거나 결석 시각 전이면 {@code INVALID_STATE}.
   */
  public void close(Instant now) {
    if (status != MeetingStatus.ONGOING || !isAbsentAt(now)) {
      throw new BusinessException(ErrorCode.INVALID_STATE);
    }
    this.status = MeetingStatus.CLOSED;
  }
}
