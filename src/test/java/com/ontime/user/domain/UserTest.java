package com.ontime.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class UserTest {

  private static final String ORIGINAL = "원래닉네임";

  /** 한글 20자. */
  private static final String HANGUL_20 = "가나다라마바사아자차카타파하가나다라마바";

  /** 이모지(서로게이트 쌍) 20개: 코드 포인트 20, UTF-16 길이 40. */
  private static final String EMOJI_20 = "😀".repeat(20);

  /** 잉글랜드 깃발: 검은 깃발(U+1F3F4) 뒤에 태그 문자(U+E0067 ... U+E007F) 6개. 코드 포인트 7개. */
  private static final String ENGLAND_FLAG = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F";

  private static User user() {
    return User.create(ORIGINAL);
  }

  /** 거절 사유별 문구까지 확인한다. 에러 코드는 사유와 상관없이 {@code VALIDATION_FAILED}. */
  private static void assertRejectedAndUnchanged(User user, String nickname, String message) {
    assertThatThrownBy(() -> user.changeNickname(nickname))
        .isInstanceOf(BusinessException.class)
        .hasMessage(message)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.VALIDATION_FAILED);
    assertThat(user.getNickname()).isEqualTo(ORIGINAL);
  }

  @Test
  @DisplayName("닉네임을 바꾸면 새 닉네임이 된다")
  void changeNickname_valid_changes() {
    // given
    User user = user();

    // when
    user.changeNickname("지각대장");

    // then
    assertThat(user.getNickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("앞뒤 공백은 지우고 가운데 공백은 남긴다")
  void changeNickname_surroundingSpaces_stripped() {
    // given
    User user = user();

    // when
    user.changeNickname("  지각 대장\t");

    // then
    assertThat(user.getNickname()).isEqualTo("지각 대장");
  }

  @Test
  @DisplayName("20자는 허용한다 (경계)")
  void changeNickname_twentyChars_allowed() {
    // given
    User user = user();

    // when
    user.changeNickname(HANGUL_20);

    // then
    assertThat(user.getNickname()).isEqualTo(HANGUL_20);
  }

  @Test
  @DisplayName("21자는 자르지 않고 거절하며 닉네임은 그대로다")
  void changeNickname_twentyOneChars_rejectedNotTruncated() {
    assertRejectedAndUnchanged(user(), HANGUL_20 + "사", User.NICKNAME_TOO_LONG_MESSAGE);
  }

  @Test
  @DisplayName("이모지 20개는 20자로 세어 허용한다 (UTF-16 길이 40)")
  void changeNickname_twentyEmojis_allowed() {
    // given
    User user = user();

    // when
    user.changeNickname(EMOJI_20);

    // then
    assertThat(user.getNickname()).isEqualTo(EMOJI_20);
  }

  @Test
  @DisplayName("이모지 21개는 거절한다")
  void changeNickname_twentyOneEmojis_rejected() {
    assertRejectedAndUnchanged(user(), EMOJI_20 + "😀", User.NICKNAME_TOO_LONG_MESSAGE);
  }

  @Test
  @DisplayName("앞뒤 공백을 빼고 20자면 공백 포함 길이가 넘어도 허용한다")
  void changeNickname_twentyCharsWithSurroundingSpaces_allowed() {
    // given
    User user = user();

    // when
    user.changeNickname("  " + HANGUL_20 + "  ");

    // then
    assertThat(user.getNickname()).isEqualTo(HANGUL_20);
  }

  @Test
  @DisplayName("1자는 허용한다 (경계)")
  void changeNickname_oneChar_allowed() {
    // given
    User user = user();

    // when
    user.changeNickname("가");

    // then
    assertThat(user.getNickname()).isEqualTo("가");
  }

  @ParameterizedTest(name = "[{index}] \"{0}\"")
  @NullSource
  @ValueSource(strings = {"", "   ", "\t\n", "　"})
  @DisplayName("null, 빈 값, 공백뿐(전각 공백 포함)이면 거절하며 닉네임은 그대로다")
  void changeNickname_blank_rejected(String nickname) {
    assertRejectedAndUnchanged(user(), nickname, User.NICKNAME_REQUIRED_MESSAGE);
  }

  @ParameterizedTest(name = "[{index}]")
  @ValueSource(
      strings = {"a\u0000b", "지각\n대장", "지각\u0007대장", "지각\u007F대장", "지각\u0085대장"})
  @DisplayName("가운데에 제어 문자(NUL, 줄바꿈, 벨, DEL, C1)가 있으면 거절하며 닉네임은 그대로다")
  void changeNickname_controlCharacter_rejected(String nickname) {
    assertRejectedAndUnchanged(user(), nickname, User.NICKNAME_UNSTORABLE_MESSAGE);
  }

  @ParameterizedTest(name = "[{index}]")
  @ValueSource(strings = {"\u00A0", "\u200B", "\u3164\u3164", "\uFFA0", "\u115F\u1160", "\u200B\u00A0\u3164"})
  @DisplayName("보이지 않는 문자(NBSP, 폭 없는 공백, 한글 채움 문자)로만 되어 있으면 공백뿐으로 보고 거절한다")
  void changeNickname_invisibleOnly_rejected(String nickname) {
    assertRejectedAndUnchanged(user(), nickname, User.NICKNAME_REQUIRED_MESSAGE);
  }

  @Test
  @DisplayName("보이는 글자 사이의 NBSP 는 허용한다 (보이지 않는 문자뿐일 때만 거절)")
  void changeNickname_visibleWithInnerNbsp_allowed() {
    // given
    User user = user();

    // when
    user.changeNickname("지각\u00A0대장");

    // then
    assertThat(user.getNickname()).isEqualTo("지각\u00A0대장");
  }

  @ParameterizedTest(name = "[{index}]")
  @ValueSource(strings = {"지각\uD800대장", "지각\uDC00", "\uD83D"})
  @DisplayName("짝이 맞지 않는 서로게이트가 있으면 거절하며 닉네임은 그대로다")
  void changeNickname_loneSurrogate_rejected(String nickname) {
    assertRejectedAndUnchanged(user(), nickname, User.NICKNAME_UNSTORABLE_MESSAGE);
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
  @DisplayName("앞뒤의 보이지 않는 문자(BOM, NBSP, 폭 없는 공백, 한글 채움 문자)를 지우고 저장한다")
  void changeNickname_surroundingInvisible_stripped(String nickname) {
    // given
    User user = user();

    // when
    user.changeNickname(nickname);

    // then
    assertThat(user.getNickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("가운데의 폭 없는 공백은 지우지 않는다 (앞뒤만 지움)")
  void changeNickname_innerZeroWidthSpace_kept() {
    // given
    User user = user();

    // when
    user.changeNickname("\u200B지각\u200B대장\u200B");

    // then
    assertThat(user.getNickname()).isEqualTo("지각\u200B대장");
  }

  @Test
  @DisplayName("앞뒤의 보이지 않는 문자를 빼고 20자면 허용한다 (지운 값으로 길이를 셈)")
  void changeNickname_twentyCharsWithSurroundingInvisible_allowed() {
    // given
    User user = user();

    // when
    user.changeNickname("\u00A0" + HANGUL_20 + "\uFEFF");

    // then
    assertThat(user.getNickname()).isEqualTo(HANGUL_20);
  }

  @Test
  @DisplayName("앞뒤의 보이지 않는 문자를 빼고 21자면 거절하며 닉네임은 그대로다")
  void changeNickname_twentyOneCharsWithSurroundingInvisible_rejected() {
    assertRejectedAndUnchanged(
        user(), "\u00A0" + HANGUL_20 + "사\uFEFF", User.NICKNAME_TOO_LONG_MESSAGE);
  }

  @Test
  @DisplayName("끝의 잉글랜드 깃발 이모지는 태그 문자까지 그대로 둔다 (지우면 검은 깃발로 바뀜)")
  void changeNickname_endsWithTagSequenceFlag_kept() {
    // given
    User user = user();

    // when
    user.changeNickname("축구" + ENGLAND_FLAG);

    // then
    assertThat(user.getNickname()).isEqualTo("축구" + ENGLAND_FLAG);
  }

  @Test
  @DisplayName("태그 문자로만 되어 있으면 (지우지 않고 남지만) 보이지 않는 문자뿐이라 거절하며 닉네임은 그대로다")
  void changeNickname_tagCharactersOnly_rejected() {
    // U+E0067 U+E0062
    assertRejectedAndUnchanged(user(), "\uDB40\uDC67\uDB40\uDC62", User.NICKNAME_REQUIRED_MESSAGE);
  }

  @Test
  @DisplayName("앞뒤의 보충 평면 서식 문자(U+1D173)도 서로게이트 쌍째로 지운다 (반쪽 서로게이트가 남지 않음)")
  void changeNickname_surroundingSupplementaryFormat_stripped() {
    // given
    User user = user();

    // when
    user.changeNickname("\uD834\uDD73지각대장\uD834\uDD73");

    // then
    assertThat(user.getNickname()).isEqualTo("지각대장");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @ValueSource(
      strings = {
        "\u0600123", // 아랍 숫자 기호 (범위 시작)
        "\u0605123", // 범위 끝
        "\u06DD123", // 아야 끝 표시
        "\u070F123", // 시리아 약어 표시
        "\u08E2123", // 아랍 디스퓨티드 끝 아야
        "\uD804\uDCBD123", // 카이티 숫자 기호 U+110BD (보충 평면)
        "\uD804\uDCCD123", // 카이티 숫자 기호 위 U+110CD
      })
  @DisplayName("맨 앞의 숫자 앞 기호(Prepended_Concatenation_Mark)는 보이는 서식 문자라 지우지 않는다")
  void changeNickname_leadingPrependedMark_kept(String nickname) {
    // given
    User user = user();

    // when
    user.changeNickname(nickname);

    // then
    assertThat(user.getNickname()).isEqualTo(nickname);
  }

  @Test
  @DisplayName("맨 앞의 태그 문자도 지우지 않는다 (태그 문자는 앞뒤 모두 지우지 않음)")
  void changeNickname_leadingTagCharacter_kept() {
    // given
    User user = user();

    // when
    user.changeNickname("\uDB40\uDC67가");

    // then
    assertThat(user.getNickname()).isEqualTo("\uDB40\uDC67가");
  }

  // ---- 거절 문구 ----

  @Test
  @DisplayName("거절 문구는 이슈에서 정한 문장 그대로다 (필드 이름 접두어 없음)")
  void nicknameMessages_exactSentences() {
    assertThat(User.NICKNAME_REQUIRED_MESSAGE).isEqualTo("닉네임을 입력해 주세요.");
    assertThat(User.NICKNAME_TOO_LONG_MESSAGE).isEqualTo("닉네임은 20자까지 쓸 수 있어요.");
    assertThat(User.NICKNAME_UNSTORABLE_MESSAGE).isEqualTo("닉네임에 쓸 수 없는 문자가 있어요.");
  }

  @Test
  @DisplayName("21자이면서 제어 문자가 있으면 길이가 아니라 쓸 수 없는 문자로 거절한다 (길이만 줄여 다시 거절당하지 않게)")
  void changeNickname_tooLongWithControlCharacter_unstorableFirst() {
    assertRejectedAndUnchanged(
        user(), HANGUL_20 + "\u0000", User.NICKNAME_UNSTORABLE_MESSAGE);
  }

  @Test
  @DisplayName("앞뒤의 보이지 않는 문자를 지우고 제어 문자만 남으면 쓸 수 없는 문자로 거절한다")
  void changeNickname_controlCharacterBetweenStrippedInvisible_unstorable() {
    assertRejectedAndUnchanged(user(), "\u3164\u0007\u3164", User.NICKNAME_UNSTORABLE_MESSAGE);
  }

  @Test
  @DisplayName("앞뒤를 지워 비는 값은 지우기 전 길이가 21자여도 길이가 아니라 입력 안내로 거절한다")
  void changeNickname_tooLongButEmptyAfterStrip_required() {
    assertRejectedAndUnchanged(
        user(), "\u3164".repeat(User.NICKNAME_MAX_LENGTH + 1), User.NICKNAME_REQUIRED_MESSAGE);
  }

  @Test
  @DisplayName("지우지 않는 태그 문자만 21자면 길이가 아니라 입력 안내로 거절한다 (보이는 글자 없음이 먼저)")
  void changeNickname_tooLongTagCharactersOnly_requiredBeforeTooLong() {
    // given: 태그 문자 U+E0067 은 앞뒤에서도 지우지 않으므로 21자가 그대로 남는다
    String tags21 = "\uDB40\uDC67".repeat(User.NICKNAME_MAX_LENGTH + 1);

    // when & then
    assertRejectedAndUnchanged(user(), tags21, User.NICKNAME_REQUIRED_MESSAGE);
  }

  @Test
  @DisplayName("태그 문자 사이 줄바꿈처럼 보이지 않으면서 쓸 수 없는 문자면 쓸 수 없는 문자로 거절한다 (우선순위)")
  void changeNickname_tagCharactersWithWhitespaceControl_unstorableBeforeRequired() {
    // given: 줄바꿈은 보이지 않는 문자이자 제어 문자다. 양옆 태그 문자가 지워지지 않아 줄바꿈이 가운데에 남는다
    String nickname = "\uDB40\uDC67\n\uDB40\uDC67";

    // when & then
    assertRejectedAndUnchanged(user(), nickname, User.NICKNAME_UNSTORABLE_MESSAGE);
  }
}
