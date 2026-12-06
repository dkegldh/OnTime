package com.ontime.group.dto;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.FineType;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.stream.Stream;

/**
 * 그룹 수정. 보낸 필드(null이 아닌 값)만 바꾼다. 하나도 보내지 않으면 {@code VALIDATION_FAILED}.
 *
 * <p>필드 하나의 범위는 생성과 같은 기준으로 여기서 검사하고, 여러 필드가 얽힌 규칙(결석 판정 시간 &gt; 유예시간, 벌금 종류별 필수값)은
 * 그룹의 현재 값과 합친 <b>바뀐 뒤의 전체 규칙</b>으로 {@link #toArrivalRule}, {@link #toFineRule} 에서 검사한다. 위도와
 * 경도는 함께 보내야 한다. 만나는 시각·날짜·요일은 바꿀 수 없다.
 */
public record UpdateMeetingGroupRequest(
    @Size(max = MeetingGroup.NAME_MAX_LENGTH) String name,
    @Size(max = Place.NAME_MAX_LENGTH) String placeName,
    @DecimalMin("-90.0") @DecimalMax("90.0") Double latitude,
    @DecimalMin("-180.0") @DecimalMax("180.0") Double longitude,
    @Min(0) @Max(60) Integer graceMinutes,
    @Min(1) @Max(180) Integer absentAfterMinutes,
    @Min(50) @Max(1000) Integer arrivalRadiusM,
    FineType fineType,
    Long fineAmount,
    String penaltyText) {

  /** 이름만 바꾸는 요청. */
  public static UpdateMeetingGroupRequest nameOnly(String name) {
    return new UpdateMeetingGroupRequest(
        name, null, null, null, null, null, null, null, null, null);
  }

  @Schema(hidden = true)
  @AssertTrue(message = "바꿀 값을 하나 이상 보내 주세요.")
  public boolean isAnyFieldPresent() {
    return name != null || changesRules();
  }

  /** 보냈다면 공백뿐이면 안 된다. 생성의 {@code @NotBlank} 와 같은 판정({@link String#isBlank})이다. */
  @Schema(hidden = true)
  @AssertTrue(message = "이름을 입력해 주세요.")
  public boolean isNameNotBlank() {
    return name == null || !name.isBlank();
  }

  /** 보냈다면 공백뿐이면 안 된다. 생성의 {@code @NotBlank} 와 같은 판정({@link String#isBlank})이다. */
  @Schema(hidden = true)
  @AssertTrue(message = "장소 이름을 입력해 주세요.")
  public boolean isPlaceNameNotBlank() {
    return placeName == null || !placeName.isBlank();
  }

  @Schema(hidden = true)
  @AssertTrue(message = "위도와 경도는 함께 보내 주세요.")
  public boolean isCoordinatesPaired() {
    return (latitude == null) == (longitude == null);
  }

  /** 장소, 지각/결석 규칙, 벌금 규칙 중 하나라도 보냈는지. 이름만 바꾸면 회차 스냅샷을 건드리지 않는다. */
  public boolean changesRules() {
    return Stream.of(
            placeName,
            latitude,
            longitude,
            graceMinutes,
            absentAfterMinutes,
            arrivalRadiusM,
            fineType,
            fineAmount,
            penaltyText)
        .anyMatch(value -> value != null);
  }

  /** 보낸 값으로 바꾼 장소. 보내지 않은 값은 {@code current} 를 따른다. */
  public Place toPlace(Place current) {
    return Place.of(
        placeName != null ? placeName : current.getName(),
        latitude != null ? latitude : current.getLatitude(),
        longitude != null ? longitude : current.getLongitude());
  }

  /**
   * 보낸 값으로 바꾼 지각/결석 규칙. 바뀐 뒤 결석 판정 시간이 유예시간보다 길지 않으면 {@code VALIDATION_FAILED} 이고, 메시지는
   * 생성과 같은 {@code absentAfterLongerThanGrace: 결석 판정 시간은 유예시간보다 길어야 해요.} 이다.
   */
  public ArrivalRule toArrivalRule(ArrivalRule current) {
    int grace = graceMinutes != null ? graceMinutes : current.getGraceMinutes();
    int absentAfter =
        absentAfterMinutes != null ? absentAfterMinutes : current.getAbsentAfterMinutes();
    // ArrivalRule.of 도 같은 검사를 하지만(최종 방어) 기본 메시지만 준다. 사용자 안내 문구는 여기서 먼저 검사해 준다.
    if (absentAfter <= grace) {
      throw absentRuleViolated();
    }
    return ArrivalRule.of(
        grace, absentAfter, arrivalRadiusM != null ? arrivalRadiusM : current.getArrivalRadiusM());
  }

  /**
   * 보낸 값으로 바꾼 벌금 규칙. 생성과 같이 MONEY는 금액 1~1,000,000원, TEXT는 벌칙 문구(100자 이내)가 필요하고, 쓰지 않는 쪽
   * 값은 버린다.
   *
   * <p>종류를 바꾸지 않으면 보내지 않은 값은 현재 값을 따른다. 종류를 바꾸면(MONEY ↔ TEXT) 이전 종류에는 새 종류의 값이 없으므로
   * 새 종류의 값을 같이 보내야 한다. 없으면 {@code VALIDATION_FAILED} 이고, 메시지는 생성과 같은 {@code fineRuleComplete:
   * 벌금은 1원~1,000,000원, 벌칙은 100자 이내로 입력해 주세요.} 이다.
   */
  public FineRule toFineRule(FineRule current) {
    FineType type = fineType != null ? fineType : current.getFineType();
    boolean sameType = type == current.getFineType();
    return switch (type) {
      case MONEY -> {
        Long amount = fineAmount != null ? fineAmount : sameType ? current.getFineAmount() : null;
        if (amount == null
            || amount < CreateMeetingGroupRequest.MIN_FINE_AMOUNT
            || amount > CreateMeetingGroupRequest.MAX_FINE_AMOUNT) {
          throw fineRuleViolated();
        }
        yield FineRule.money(amount);
      }
      case TEXT -> {
        String text = penaltyText != null ? penaltyText : sameType ? current.getPenaltyText() : null;
        if (text == null || text.isBlank() || text.length() > FineRule.PENALTY_TEXT_MAX_LENGTH) {
          throw fineRuleViolated();
        }
        yield FineRule.text(text);
      }
    };
  }

  /** 생성의 {@code @AssertTrue} 실패 응답과 같은 "필드 이름: 문구" 형식의 메시지. */
  private static BusinessException absentRuleViolated() {
    return new BusinessException(
        ErrorCode.VALIDATION_FAILED,
        CreateMeetingGroupRequest.ABSENT_RULE_FIELD
            + ": "
            + CreateMeetingGroupRequest.ABSENT_RULE_MESSAGE);
  }

  private static BusinessException fineRuleViolated() {
    return new BusinessException(
        ErrorCode.VALIDATION_FAILED,
        CreateMeetingGroupRequest.FINE_RULE_FIELD
            + ": "
            + CreateMeetingGroupRequest.FINE_RULE_MESSAGE);
  }
}
