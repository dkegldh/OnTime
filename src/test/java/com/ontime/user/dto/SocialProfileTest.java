package com.ontime.user.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.user.domain.SocialProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SocialProfileTest {

  private static final String URL_PREFIX = "https://img.example.com/";

  /** 잉글랜드 깃발: 검은 깃발(U+1F3F4) 뒤에 태그 문자(U+E0067 ... U+E007F) 6개. 코드 포인트 7개. */
  private static final String ENGLAND_FLAG = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F";

  /** 길이가 정확히 {@code length} 인 URL. */
  private static String urlOfLength(int length) {
    return URL_PREFIX + "a".repeat(length - URL_PREFIX.length());
  }

  private static SocialProfile profile(String nickname, String imageUrl) {
    return SocialProfile.of(SocialProvider.KAKAO, "123", nickname, imageUrl);
  }

  @Test
  @DisplayName("닉네임이 정확히 20자면 그대로 쓴다")
  void of_nicknameOfTwentyChars_keptAsIs() {
    // given
    String nickname = "가나다라마바사아자차카타파하가나다라마바";

    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo("가나다라마바사아자차카타파하가나다라마바");
  }

  @Test
  @DisplayName("닉네임이 21자면 앞 20자로 자른다")
  void of_nicknameOfTwentyOneChars_truncatedToTwenty() {
    // when
    SocialProfile profile = profile("가나다라마바사아자차카타파하가나다라마바사", null);

    // then
    assertThat(profile.nickname()).isEqualTo("가나다라마바사아자차카타파하가나다라마바");
  }

  @Test
  @DisplayName("이모지 닉네임은 코드 포인트 20개로 잘라 서로게이트 쌍이 반으로 갈리지 않는다")
  void of_emojiNicknameOverLimit_truncatedByCodePoints() {
    // given: 이모지 21개 (UTF-16 길이 42)
    String nickname = "😀".repeat(21);

    // when
    SocialProfile profile = profile(nickname, null);

    // then: 이모지 20개 = UTF-16 길이 40
    assertThat(profile.nickname()).isEqualTo("😀".repeat(20));
    assertThat(profile.nickname()).hasSize(40);
  }

  @Test
  @DisplayName("닉네임 앞뒤 공백은 지운다")
  void of_nicknameWithSurroundingSpaces_stripped() {
    // when
    SocialProfile profile = profile("  지각대장  ", null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("자른 닉네임 끝이 공백이면 지운다")
  void of_truncationEndsWithSpace_trailingSpaceStripped() {
    // given: 20번째 글자가 공백
    String nickname = "가나다라마바사아자차카타파하가나다라마 바";

    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo("가나다라마바사아자차카타파하가나다라마");
  }

  @Test
  @DisplayName("닉네임이 없으면 기본 닉네임 '사용자'를 쓴다")
  void of_nullNickname_usesDefault() {
    // when
    SocialProfile profile = profile(null, null);

    // then
    assertThat(profile.nickname()).isEqualTo("사용자");
  }

  @Test
  @DisplayName("닉네임이 공백뿐이면 기본 닉네임 '사용자'를 쓴다")
  void of_blankNickname_usesDefault() {
    // when
    SocialProfile profile = profile("   ", null);

    // then
    assertThat(profile.nickname()).isEqualTo("사용자");
  }

  @Test
  @DisplayName("프로필 이미지 URL이 정확히 255자면 그대로 쓴다")
  void of_imageUrlOf255Chars_kept() {
    // given
    String url = urlOfLength(255);

    // when
    SocialProfile profile = profile("닉", url);

    // then
    assertThat(profile.profileImageUrl()).isEqualTo(url).hasSize(255);
  }

  @Test
  @DisplayName("프로필 이미지 URL이 256자면 자르지 않고 버린다")
  void of_imageUrlOf256Chars_dropped() {
    // when
    SocialProfile profile = profile("닉", urlOfLength(256));

    // then
    assertThat(profile.profileImageUrl()).isNull();
  }

  @Test
  @DisplayName("프로필 이미지 URL이 공백뿐이면 null")
  void of_blankImageUrl_null() {
    // when
    SocialProfile profile = profile("닉", "  ");

    // then
    assertThat(profile.profileImageUrl()).isNull();
  }

  @Test
  @DisplayName("앞 공백을 먼저 지운 뒤 자르므로, 앞에 공백이 있는 20자 닉네임은 20자를 모두 유지한다")
  void of_leadingSpacesPlusTwentyChars_keepsAllTwenty() {
    // when
    SocialProfile profile = profile("   가나다라마바사아자차카타파하가나다라마바", null);

    // then
    assertThat(profile.nickname()).isEqualTo("가나다라마바사아자차카타파하가나다라마바");
  }

  @Test
  @DisplayName("전각 공백(U+3000)도 앞뒤 공백으로 보고 지운다")
  void of_nicknameWithIdeographicSpaces_stripped() {
    // when
    SocialProfile profile = profile("\u3000지각대장\u3000", null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("프로필 이미지 URL 앞뒤 공백은 지운다")
  void of_imageUrlWithSurroundingSpaces_stripped() {
    // when
    SocialProfile profile = profile("닉", "  https://k.kakaocdn.net/a.jpg  ");

    // then
    assertThat(profile.profileImageUrl()).isEqualTo("https://k.kakaocdn.net/a.jpg");
  }

  @Test
  @DisplayName("제공자 사용자 식별자가 없으면 거절한다")
  void of_nullProviderUserId_rejected() {
    // when, then
    assertThatThrownBy(() -> SocialProfile.of(SocialProvider.GOOGLE, null, "닉", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("제공자 사용자 식별자가 공백이면 거절한다")
  void of_blankProviderUserId_rejected() {
    // when, then
    assertThatThrownBy(() -> SocialProfile.of(SocialProvider.GOOGLE, " ", "닉", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("제공자 사용자 식별자는 255자까지 받는다")
  void of_providerUserIdOf255Chars_accepted() {
    // when
    SocialProfile profile = SocialProfile.of(SocialProvider.GOOGLE, "1".repeat(255), "닉", null);

    // then
    assertThat(profile.providerUserId()).isEqualTo("1".repeat(255));
  }

  @Test
  @DisplayName("제공자 사용자 식별자가 256자면 거절한다")
  void of_providerUserIdOf256Chars_rejected() {
    // when, then
    assertThatThrownBy(
            () -> SocialProfile.of(SocialProvider.GOOGLE, "1".repeat(256), "닉", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  // ---- 저장할 수 없는 문자 / 보이지 않는 문자 (#48) ----

  @Test
  @DisplayName("닉네임의 NUL 은 지운다 (거절하지 않음)")
  void of_nicknameWithNul_nulRemoved() {
    // when
    SocialProfile profile = profile("지각\u0000대장", null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각대장");
  }

  @ParameterizedTest(name = "[{index}]")
  @ValueSource(strings = {"지각\n대장", "지각\u0007대장", "지각\u007F대장", "지각\u0085대장"})
  @DisplayName("가운데의 제어 문자(줄바꿈, 벨, DEL, C1)는 지운다")
  void of_nicknameWithControlCharacter_removed(String nickname) {
    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각대장");
  }

  @ParameterizedTest(name = "[{index}]")
  @ValueSource(strings = {"지각\uD800대장", "지각\uDC00대장"})
  @DisplayName("짝이 맞지 않는 서로게이트는 지운다")
  void of_nicknameWithLoneSurrogate_removed(String nickname) {
    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("짝이 맞는 서로게이트(이모지)는 지우지 않는다")
  void of_nicknameWithEmoji_emojiKept() {
    // when
    SocialProfile profile = profile("지각😀대장", null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각😀대장");
  }

  @Test
  @DisplayName("저장할 수 없는 문자만 있으면 지운 결과가 비어 기본 닉네임 '사용자'를 쓴다")
  void of_nicknameOnlyUnstorable_usesDefault() {
    // when
    SocialProfile profile = profile("\u0000\uD800\u0007", null);

    // then
    assertThat(profile.nickname()).isEqualTo(SocialProfile.DEFAULT_NICKNAME);
  }

  @ParameterizedTest(name = "[{index}]")
  @ValueSource(strings = {"\u3164\u3164", "\u00A0", "\u200B", "\uFFA0", "\u115F\u1160"})
  @DisplayName("보이지 않는 문자(한글 채움 문자, NBSP, 폭 없는 공백)로만 되어 있으면 기본 닉네임 '사용자'를 쓴다")
  void of_nicknameInvisibleOnly_usesDefault(String nickname) {
    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo(SocialProfile.DEFAULT_NICKNAME);
  }

  @Test
  @DisplayName("보이는 글자 사이의 NBSP 는 그대로 둔다")
  void of_visibleNicknameWithInnerNbsp_kept() {
    // when
    SocialProfile profile = profile("지각\u00A0대장", null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각\u00A0대장");
  }

  @Test
  @DisplayName("NUL 을 먼저 지운 뒤 앞뒤 공백을 지운다 (NUL 바깥의 공백도 남지 않음)")
  void of_nulOutsideSpaces_removedThenStripped() {
    // when
    SocialProfile profile = profile("\u0000  지각대장  \u0000", null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("NUL 을 먼저 지운 뒤 20자로 자른다 (NUL 이 20자 안의 자리를 차지하지 않음)")
  void of_nulBeforeTruncation_removedFirst() {
    // given: NUL 5개 + 한글 21자
    String nickname = "\u0000".repeat(5) + "가나다라마바사아자차카타파하가나다라마바사";

    // when
    SocialProfile profile = profile(nickname, null);

    // then: 한글 앞 20자
    assertThat(profile.nickname()).isEqualTo("가나다라마바사아자차카타파하가나다라마바");
  }

  @Test
  @DisplayName("앞의 보이지 않는 문자를 먼저 지운 뒤 자르므로, 앞에 한글 채움 문자 20개가 있어도 보이는 글자가 남는다")
  void of_leadingInvisibleBeforeTruncation_strippedFirst() {
    // given: 한글 채움 문자 20개 + 보이는 글자 (#50 전에는 앞 20자가 채움 문자뿐이라 '사용자')
    String nickname = "\u3164".repeat(20) + "가";

    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo("가");
  }

  @Test
  @DisplayName("원본은 20자를 넘어도 NUL 을 지워 20자 이하가 되면 자르지 않는다 (길이를 원본이 아니라 지운 값으로 셈)")
  void of_shortNicknamePaddedWithNul_keptWhole() {
    // given: "가" + NUL 20개 (원본 21자, 지운 뒤 1자)
    String nickname = "가" + "\u0000".repeat(20);

    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo("가");
  }

  @Test
  @DisplayName("자른 끝(20번째 글자)이 전각 공백이면 지운다")
  void of_truncationEndsWithIdeographicSpace_stripped() {
    // given: 한글 19자 + 전각 공백 + 한글 1자 (21자)
    String nickname = "가나다라마바사아자차카타파하가나다라마" + "\u3000" + "바";

    // when
    SocialProfile profile = profile(nickname, null);

    // then: 앞 20자에서 끝의 전각 공백을 지운 19자
    assertThat(profile.nickname()).isEqualTo("가나다라마바사아자차카타파하가나다라마");
  }

  @Test
  @DisplayName("저장할 수 없는 문자를 지우면 보이지 않는 문자만 남는 닉네임은 기본 닉네임 '사용자'를 쓴다")
  void of_unstorableAndInvisibleOnly_usesDefault() {
    // when
    SocialProfile profile = profile("\u0000\u3164", null);

    // then
    assertThat(profile.nickname()).isEqualTo(SocialProfile.DEFAULT_NICKNAME);
  }

  // ---- 앞뒤의 보이지 않는 문자 (#50) ----

  @ParameterizedTest(name = "[{index}] {0}")
  @ValueSource(
      strings = {
        "\uFEFF지각대장", // BOM
        "\u00A0지각대장\u00A0", // NBSP
        "\u2007지각대장\u202F", // 숫자 폭 공백, 좁은 NBSP
        "\u200B지각대장\u200B", // 폭 없는 공백
        "\u3164지각대장\uFFA0", // 한글 채움 문자
        " \uFEFF\u00A0\u200B 지각대장 \u200B\u00A0 ", // 일반 공백과 섞임
      })
  @DisplayName("닉네임 앞뒤의 보이지 않는 문자(BOM, NBSP, 폭 없는 공백, 한글 채움 문자)는 지운다")
  void of_nicknameWithSurroundingInvisible_stripped(String nickname) {
    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("가운데의 폭 없는 공백은 지우지 않는다 (앞뒤만 지움)")
  void of_nicknameWithInnerZeroWidthSpace_kept() {
    // when
    SocialProfile profile = profile("\u200B지각\u200B대장\u200B", null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각\u200B대장");
  }

  @Test
  @DisplayName("앞의 BOM 을 먼저 지운 뒤 자르므로, BOM 이 붙은 20자 닉네임은 20자를 모두 유지한다")
  void of_leadingBomPlusTwentyChars_keepsAllTwenty() {
    // given
    String hangul20 = "가나다라마바사아자차카타파하가나다라마바";

    // when
    SocialProfile profile = profile("\uFEFF" + hangul20, null);

    // then
    assertThat(profile.nickname()).isEqualTo(hangul20);
  }

  @Test
  @DisplayName("자른 끝(20번째 글자)이 폭 없는 공백이면 지운다")
  void of_truncationEndsWithZeroWidthSpace_stripped() {
    // given: 한글 19자 + 폭 없는 공백 + 한글 1자 (21자)
    String nickname = "가나다라마바사아자차카타파하가나다라마" + "\u200B" + "바";

    // when
    SocialProfile profile = profile(nickname, null);

    // then: 앞 20자에서 끝의 폭 없는 공백을 지운 19자
    assertThat(profile.nickname()).isEqualTo("가나다라마바사아자차카타파하가나다라마");
  }

  @Test
  @DisplayName("끝의 잉글랜드 깃발 이모지는 태그 문자까지 그대로 둔다 (지우면 검은 깃발로 바뀜)")
  void of_nicknameEndsWithTagSequenceFlag_kept() {
    // when
    SocialProfile profile = profile("축구" + ENGLAND_FLAG, null);

    // then
    assertThat(profile.nickname()).isEqualTo("축구" + ENGLAND_FLAG);
  }

  @Test
  @DisplayName("태그 문자로만 되어 있으면 지우지 않고 남지만 보이지 않는 문자뿐이라 기본 닉네임 '사용자'를 쓴다")
  void of_nicknameTagCharactersOnly_usesDefault() {
    // when: U+E0067 U+E0062 (태그 문자 2개)
    SocialProfile profile = profile("\uDB40\uDC67\uDB40\uDC62", null);

    // then
    assertThat(profile.nickname()).isEqualTo(SocialProfile.DEFAULT_NICKNAME);
  }

  @Test
  @DisplayName("자른 앞 20자가 모두 태그 문자(지우지 않는 보이지 않는 문자)면 기본 닉네임 '사용자'를 쓴다 (자른 뒤에 판정)")
  void of_truncatedToTagCharactersOnly_usesDefault() {
    // given: 태그 문자 20개 + 보이는 글자 (자르기 전에는 보이는 글자가 있음)
    String nickname = "\uDB40\uDC67".repeat(20) + "가";

    // when
    SocialProfile profile = profile(nickname, null);

    // then
    assertThat(profile.nickname()).isEqualTo(SocialProfile.DEFAULT_NICKNAME);
  }

  @Test
  @DisplayName("앞뒤의 보충 평면 서식 문자(U+1D173)도 서로게이트 쌍째로 지운다 (반쪽 서로게이트가 남지 않음)")
  void of_nicknameWithSurroundingSupplementaryFormat_stripped() {
    // when
    SocialProfile profile = profile("\uD834\uDD73지각대장\uD834\uDD73", null);

    // then
    assertThat(profile.nickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("맨 앞의 아랍 숫자 기호(U+0600)는 보이는 서식 문자라 지우지 않는다")
  void of_nicknameWithLeadingPrependedMark_kept() {
    // when
    SocialProfile profile = profile("\u0600123", null);

    // then
    assertThat(profile.nickname()).isEqualTo("\u0600123");
  }
}
