package com.ontime.meeting.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DistanceTextTest {

  @ParameterizedTest(name = "{0}m → {1}")
  @CsvSource({
    "0.0, 0m",
    "200.0, 200m",
    "200.0001, 210m",
    "201.26, 210m",
    "204.9, 210m",
    "990.0, 990m",
  })
  @DisplayName("1km 미만은 10m 단위로 올린다 (10m 배수는 그대로, 조금이라도 넘으면 다음 10m)")
  void of_underOneKm_ceilsToTenMeters(double meters, String expected) {
    // when
    String text = DistanceText.of(meters);

    // then
    assertThat(text).isEqualTo(expected);
  }

  @ParameterizedTest(name = "{0}m → {1}")
  @CsvSource(
      delimiter = '|',
      value = {
        "990.01 | 1.0km",
        "999.9 | 1.0km",
        "1000.0 | 1.0km",
        "1000.01 | 1.1km",
        "1234.0 | 1.3km",
        "12345678.0 | 12,345.7km",
      })
  @DisplayName("10m 단위로 올린 값이 1km 이상이면 0.1km 단위로 올려 km 로 보인다 (990m 를 조금 넘으면 1.0km)")
  void of_oneKmOrMore_ceilsToHundredMetersInKm(double meters, String expected) {
    // when
    String text = DistanceText.of(meters);

    // then
    assertThat(text).isEqualTo(expected);
  }

  @Test
  @DisplayName("천 단위 구분 기호는 서버 locale 과 관계없이 쉼표다")
  void of_nonEnglishDefaultLocale_usesCommaGrouping() {
    // given: 독일어 locale 의 기본 구분 기호는 마침표다
    Locale original = Locale.getDefault();
    Locale.setDefault(Locale.GERMANY);
    try {
      // when
      String text = DistanceText.of(12_345_678.0);

      // then
      assertThat(text).isEqualTo("12,345.7km");
    } finally {
      Locale.setDefault(original);
    }
  }
}
