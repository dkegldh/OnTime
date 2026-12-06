package com.ontime.group.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.FineType;
import com.ontime.group.domain.Place;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 그룹 수정 요청의 부분 수정: 보낸 값만 바꾸고, 현재 값과 합친 바뀐 뒤의 전체 규칙으로 검사한다. */
class UpdateMeetingGroupRequestTest {

  private static final Place PLACE = Place.of("강남역", 37.4979, 127.0276);
  // 유예 5분, 결석 판정 60분, 반경 200m
  private static final ArrivalRule ARRIVAL = ArrivalRule.of(5, 60, 200);
  private static final FineRule MONEY_3000 = FineRule.money(3000);
  private static final FineRule TEXT_COFFEE = FineRule.text("커피 사기");

  private static UpdateMeetingGroupRequest place(String name, Double lat, Double lng) {
    return new UpdateMeetingGroupRequest(null, name, lat, lng, null, null, null, null, null, null);
  }

  private static UpdateMeetingGroupRequest arrival(
      Integer grace, Integer absentAfter, Integer radius) {
    return new UpdateMeetingGroupRequest(
        null, null, null, null, grace, absentAfter, radius, null, null, null);
  }

  private static UpdateMeetingGroupRequest fine(FineType type, Long amount, String text) {
    return new UpdateMeetingGroupRequest(
        null, null, null, null, null, null, null, type, amount, text);
  }

  private static void assertRejected(Runnable call, String expectedMessage) {
    assertThatThrownBy(call::run)
        .isInstanceOf(BusinessException.class)
        .hasMessage(expectedMessage)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
  }

  /** 결석 판정 시간 &gt; 유예시간 위반. 생성의 {@code @AssertTrue} 응답과 같은 "필드 이름: 문구" 형식이다. */
  private static void assertAbsentRuleRejected(Runnable call) {
    assertRejected(call, "absentAfterLongerThanGrace: 결석 판정 시간은 유예시간보다 길어야 해요.");
  }

  /** 벌금 종류별 필수값 위반. 생성의 {@code @AssertTrue} 응답과 같은 "필드 이름: 문구" 형식이다. */
  private static void assertFineRuleRejected(Runnable call) {
    assertRejected(call, "fineRuleComplete: 벌금은 1원~1,000,000원, 벌칙은 100자 이내로 입력해 주세요.");
  }

  // ---- 무엇을 보냈는지 ----

  @Test
  @DisplayName("이름만 보내면 규칙 변경이 아니다 (회차 스냅샷을 건드리지 않음)")
  void changesRules_nameOnly_false() {
    // given
    UpdateMeetingGroupRequest request = UpdateMeetingGroupRequest.nameOnly("토요일 모임");

    // when & then
    assertThat(request.changesRules()).isFalse();
    assertThat(request.isAnyFieldPresent()).isTrue();
  }

  @Test
  @DisplayName("벌칙 문구만 보내도 규칙 변경이다")
  void changesRules_onlyPenaltyText_true() {
    // given
    UpdateMeetingGroupRequest request = fine(null, null, "아이스크림");

    // when & then
    assertThat(request.changesRules()).isTrue();
  }

  @Test
  @DisplayName("벌금 종류만 보내도 규칙 변경이다")
  void changesRules_onlyFineType_true() {
    // given
    UpdateMeetingGroupRequest request = fine(FineType.MONEY, null, null);

    // when & then
    assertThat(request.changesRules()).isTrue();
  }

  @Test
  @DisplayName("반경만 보내도 규칙 변경이다")
  void changesRules_onlyRadius_true() {
    // given
    UpdateMeetingGroupRequest request = arrival(null, null, 300);

    // when & then
    assertThat(request.changesRules()).isTrue();
  }

  @Test
  @DisplayName("아무 값도 보내지 않으면 검증에 실패한다")
  void isAnyFieldPresent_empty_false() {
    // given
    UpdateMeetingGroupRequest request = UpdateMeetingGroupRequest.nameOnly(null);

    // when & then
    assertThat(request.isAnyFieldPresent()).isFalse();
  }

  @Test
  @DisplayName("위도만 보내면 검증에 실패한다")
  void isCoordinatesPaired_latitudeOnly_false() {
    assertThat(place(null, 37.5, null).isCoordinatesPaired()).isFalse();
  }

  @Test
  @DisplayName("경도만 보내면 검증에 실패한다")
  void isCoordinatesPaired_longitudeOnly_false() {
    assertThat(place(null, null, 127.0).isCoordinatesPaired()).isFalse();
  }

  @Test
  @DisplayName("위도와 경도를 함께 보내면 통과한다")
  void isCoordinatesPaired_both_true() {
    assertThat(place(null, 37.5, 127.0).isCoordinatesPaired()).isTrue();
  }

  @Test
  @DisplayName("위도와 경도를 모두 생략하면 통과한다")
  void isCoordinatesPaired_neither_true() {
    assertThat(place("역삼역", null, null).isCoordinatesPaired()).isTrue();
  }

  // ---- 공백 판정: 생성의 @NotBlank(String.isBlank)와 같다 ----

  @ParameterizedTest(name = "\"{0}\"")
  @ValueSource(strings = {"   ", "\t\n", "\u001C", " "})
  @DisplayName("이름이 공백 문자뿐이면(제어 공백, 유니코드 공백 포함) 검증에 실패한다")
  void isNameNotBlank_whitespaceOnly_false(String name) {
    assertThat(UpdateMeetingGroupRequest.nameOnly(name).isNameNotBlank()).isFalse();
  }

  @ParameterizedTest(name = "\"{0}\"")
  @ValueSource(strings = {"   ", "\t\n", "\u001C", " "})
  @DisplayName("장소 이름이 공백 문자뿐이면(제어 공백, 유니코드 공백 포함) 검증에 실패한다")
  void isPlaceNameNotBlank_whitespaceOnly_false(String placeName) {
    assertThat(place(placeName, null, null).isPlaceNameNotBlank()).isFalse();
  }

  @Test
  @DisplayName("이름에 앞뒤 공백이 있어도 글자가 있으면 통과한다")
  void isNameNotBlank_textWithSpaces_true() {
    assertThat(UpdateMeetingGroupRequest.nameOnly(" 모임 ").isNameNotBlank()).isTrue();
  }

  @Test
  @DisplayName("이름을 생략(null)하면 공백 검사를 통과한다")
  void isNameNotBlank_null_true() {
    assertThat(UpdateMeetingGroupRequest.nameOnly(null).isNameNotBlank()).isTrue();
  }

  @Test
  @DisplayName("장소 이름에 앞뒤 공백이 있어도 글자가 있으면 통과한다")
  void isPlaceNameNotBlank_textWithSpaces_true() {
    assertThat(place(" 역삼역 ", null, null).isPlaceNameNotBlank()).isTrue();
  }

  @Test
  @DisplayName("장소 이름을 생략(null)하면 공백 검사를 통과한다")
  void isPlaceNameNotBlank_null_true() {
    assertThat(place(null, 37.5, 127.0).isPlaceNameNotBlank()).isTrue();
  }

  // ---- 장소 ----

  @Test
  @DisplayName("장소 이름만 보내면 좌표는 그대로다")
  void toPlace_nameOnly_keepsCoordinates() {
    // when
    Place merged = place("역삼역", null, null).toPlace(PLACE);

    // then
    assertThat(merged.getName()).isEqualTo("역삼역");
    assertThat(merged.getLatitude()).isEqualTo(37.4979);
    assertThat(merged.getLongitude()).isEqualTo(127.0276);
  }

  @Test
  @DisplayName("좌표만 보내면 장소 이름은 그대로다")
  void toPlace_coordinatesOnly_keepsName() {
    // when
    Place merged = place(null, 37.5006, 127.0364).toPlace(PLACE);

    // then
    assertThat(merged.getName()).isEqualTo("강남역");
    assertThat(merged.getLatitude()).isEqualTo(37.5006);
    assertThat(merged.getLongitude()).isEqualTo(127.0364);
  }

  // ---- 지각/결석 규칙: 바뀐 뒤 결석 판정 시간 > 유예시간 ----

  @Test
  @DisplayName("유예시간만 보내 결석 판정 시간(60분)과 같아지면 거절한다")
  void toArrivalRule_graceEqualsCurrentAbsentAfter_rejected() {
    assertAbsentRuleRejected(() -> arrival(60, null, null).toArrivalRule(ARRIVAL));
  }

  @Test
  @DisplayName("유예시간만 보내 결석 판정 시간(60분)보다 1분 짧으면 통과하고 나머지는 그대로다")
  void toArrivalRule_graceOneLessThanCurrentAbsentAfter_merged() {
    // when
    ArrivalRule merged = arrival(59, null, null).toArrivalRule(ARRIVAL);

    // then
    assertThat(merged.getGraceMinutes()).isEqualTo(59);
    assertThat(merged.getAbsentAfterMinutes()).isEqualTo(60);
    assertThat(merged.getArrivalRadiusM()).isEqualTo(200);
  }

  @Test
  @DisplayName("결석 판정 시간만 보내 유예시간(5분)과 같아지면 거절한다")
  void toArrivalRule_absentAfterEqualsCurrentGrace_rejected() {
    assertAbsentRuleRejected(() -> arrival(null, 5, null).toArrivalRule(ARRIVAL));
  }

  @Test
  @DisplayName("결석 판정 시간만 보내 유예시간(5분)보다 1분 길면 통과한다")
  void toArrivalRule_absentAfterOneMoreThanCurrentGrace_merged() {
    // when
    ArrivalRule merged = arrival(null, 6, null).toArrivalRule(ARRIVAL);

    // then
    assertThat(merged.getGraceMinutes()).isEqualTo(5);
    assertThat(merged.getAbsentAfterMinutes()).isEqualTo(6);
  }

  @Test
  @DisplayName("유예와 결석 판정 시간을 함께 바꾸면 새 값끼리 비교한다 (현재 값과 비교하지 않음)")
  void toArrivalRule_bothChanged_comparesNewValues() {
    // when: 결석 판정 3분은 현재 유예(5분)보다 짧지만, 새 유예 2분보다 길다
    ArrivalRule merged = arrival(2, 3, null).toArrivalRule(ARRIVAL);

    // then
    assertThat(merged.getGraceMinutes()).isEqualTo(2);
    assertThat(merged.getAbsentAfterMinutes()).isEqualTo(3);
  }

  @Test
  @DisplayName("반경만 보내면 유예·결석 판정 시간은 그대로다")
  void toArrivalRule_radiusOnly_keepsTimes() {
    // when
    ArrivalRule merged = arrival(null, null, 500).toArrivalRule(ARRIVAL);

    // then
    assertThat(merged.getGraceMinutes()).isEqualTo(5);
    assertThat(merged.getAbsentAfterMinutes()).isEqualTo(60);
    assertThat(merged.getArrivalRadiusM()).isEqualTo(500);
  }

  // ---- 벌금 규칙 ----

  @Test
  @DisplayName("MONEY 그룹에 금액만 보내면 금액이 바뀐다")
  void toFineRule_moneyGroupAmountOnly_changesAmount() {
    // when
    FineRule merged = fine(null, 5000L, null).toFineRule(MONEY_3000);

    // then
    assertThat(merged.getFineType()).isEqualTo(FineType.MONEY);
    assertThat(merged.getFineAmount()).isEqualTo(5000L);
  }

  @ParameterizedTest(name = "{0}원")
  @ValueSource(longs = {1L, 1_000_000L})
  @DisplayName("MONEY 그룹의 금액은 1원과 1,000,000원까지 허용한다")
  void toFineRule_amountAtBound_merged(long amount) {
    assertThat(fine(null, amount, null).toFineRule(MONEY_3000).getFineAmount()).isEqualTo(amount);
  }

  @ParameterizedTest(name = "{0}원")
  @ValueSource(longs = {0L, 1_000_001L})
  @DisplayName("MONEY 그룹의 금액이 0원이거나 1,000,001원이면 거절한다")
  void toFineRule_amountOutOfBound_rejected(long amount) {
    assertFineRuleRejected(() -> fine(null, amount, null).toFineRule(MONEY_3000));
  }

  @Test
  @DisplayName("TEXT 그룹에 벌칙 문구만 보내면 문구가 바뀐다")
  void toFineRule_textGroupTextOnly_changesText() {
    // when
    FineRule merged = fine(null, null, "아이스크림 사기").toFineRule(TEXT_COFFEE);

    // then
    assertThat(merged.getFineType()).isEqualTo(FineType.TEXT);
    assertThat(merged.getPenaltyText()).isEqualTo("아이스크림 사기");
    assertThat(merged.getFineAmount()).isZero();
  }

  @Test
  @DisplayName("TEXT 그룹의 벌칙 문구가 공백뿐이면 거절한다")
  void toFineRule_blankText_rejected() {
    assertFineRuleRejected(() -> fine(null, null, "   ").toFineRule(TEXT_COFFEE));
  }

  @Test
  @DisplayName("TEXT 그룹의 벌칙 문구가 101자면 거절한다")
  void toFineRule_text101_rejected() {
    assertFineRuleRejected(() -> fine(null, null, "가".repeat(101)).toFineRule(TEXT_COFFEE));
  }

  @Test
  @DisplayName("TEXT 그룹의 벌칙 문구는 100자까지 허용한다")
  void toFineRule_text100_merged() {
    assertThat(fine(null, null, "가".repeat(100)).toFineRule(TEXT_COFFEE).getPenaltyText())
        .hasSize(100);
  }

  @Test
  @DisplayName("TEXT 그룹에 금액만 보내면 생성과 같이 금액을 버리고 규칙은 그대로다")
  void toFineRule_textGroupAmountOnly_ignoresAmount() {
    // when
    FineRule merged = fine(null, 5000L, null).toFineRule(TEXT_COFFEE);

    // then
    assertThat(merged.getFineType()).isEqualTo(FineType.TEXT);
    assertThat(merged.getFineAmount()).isZero();
    assertThat(merged.getPenaltyText()).isEqualTo("커피 사기");
  }

  @Test
  @DisplayName("MONEY에서 TEXT로 바꾸면서 벌칙 문구를 보내지 않으면 거절한다")
  void toFineRule_moneyToTextWithoutText_rejected() {
    assertFineRuleRejected(() -> fine(FineType.TEXT, null, null).toFineRule(MONEY_3000));
  }

  @Test
  @DisplayName("MONEY에서 TEXT로 바꾸면 금액은 0이 되고 벌칙 문구가 저장된다")
  void toFineRule_moneyToTextWithText_switches() {
    // when
    FineRule merged = fine(FineType.TEXT, null, "커피 사기").toFineRule(MONEY_3000);

    // then
    assertThat(merged.getFineType()).isEqualTo(FineType.TEXT);
    assertThat(merged.getFineAmount()).isZero();
    assertThat(merged.getPenaltyText()).isEqualTo("커피 사기");
  }

  @Test
  @DisplayName("TEXT에서 MONEY로 바꾸면서 금액을 보내지 않으면 거절한다 (TEXT의 금액 0을 이어받지 않음)")
  void toFineRule_textToMoneyWithoutAmount_rejected() {
    assertFineRuleRejected(() -> fine(FineType.MONEY, null, null).toFineRule(TEXT_COFFEE));
  }

  @Test
  @DisplayName("TEXT에서 MONEY로 바꾸면 벌칙 문구는 버려진다")
  void toFineRule_textToMoneyWithAmount_switches() {
    // when
    FineRule merged = fine(FineType.MONEY, 4000L, null).toFineRule(TEXT_COFFEE);

    // then
    assertThat(merged.getFineType()).isEqualTo(FineType.MONEY);
    assertThat(merged.getFineAmount()).isEqualTo(4000L);
    assertThat(merged.getPenaltyText()).isNull();
  }

  @Test
  @DisplayName("같은 종류를 다시 보내면 보내지 않은 값은 현재 값을 따른다")
  void toFineRule_sameTypeResent_keepsCurrentValue() {
    // when
    FineRule merged = fine(FineType.MONEY, null, null).toFineRule(MONEY_3000);

    // then
    assertThat(merged.getFineAmount()).isEqualTo(3000L);
  }
}
