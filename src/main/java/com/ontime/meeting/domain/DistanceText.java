package com.ontime.meeting.domain;

import java.util.Locale;

/**
 * 사용자에게 보여줄 거리 문구. GPS 오차가 수십 m 라 1m 단위는 의미가 없어서 1km 미만은 10m 단위, 1km 이상은 0.1km 단위로 보인다.
 *
 * <p>반올림이 아니라 <b>올림</b>이다. 반경 밖 안내에 쓰이므로, 반올림하면 반경 200m 에서 201m 떨어진 사용자에게 "200m 떨어져
 * 있어요. 200m 안에서 눌러 주세요." 처럼 반경과 같거나 작은 거리가 보일 수 있다. 올림한 값은 실제 거리 이상이라 반경 밖이면 항상 반경보다
 * 크게 보인다.
 */
final class DistanceText {

  private static final long METERS_PER_KM = 1_000;

  private DistanceText() {}

  /**
   * 예: {@code 201.3 → "210m"}, {@code 990.0 → "990m"}, {@code 995 → "1.0km"}, {@code 1234 →
   * "1.3km"}, {@code 12_345_678 → "12,345.7km"}.
   */
  static String of(double meters) {
    long tens = (long) Math.ceil(meters / 10);
    if (tens * 10 < METERS_PER_KM) {
      return (tens * 10) + "m";
    }
    long hundreds = (long) Math.ceil(meters / 100);
    // 천 단위 구분 기호가 서버 locale 에 따라 바뀌지 않게 고정한다
    return String.format(Locale.ROOT, "%,d.%dkm", hundreds / 10, hundreds % 10);
  }
}
