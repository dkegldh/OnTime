package com.ontime.user.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ontime.TestcontainersConfiguration;
import com.ontime.global.auth.jwt.JwtProvider;
import com.ontime.support.DatabaseCleaner;
import com.ontime.support.MutableClock;
import com.ontime.support.MutableClockConfig;
import com.ontime.user.domain.User;
import com.ontime.user.repository.UserRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

/** 내 정보 조회와 닉네임 변경 API 통합 테스트. 실제 PostgreSQL 에 저장한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class UserControllerTest {

  private static final String ME = "/api/v1/users/me";

  /** 닉네임 거절 문구. 프론트가 그대로 보여주는 문장이라 User 의 상수를 쓰지 않고 문장 그대로 적는다. */
  private static final String REQUIRED = "닉네임을 입력해 주세요.";

  private static final String TOO_LONG = "닉네임은 20자까지 쓸 수 있어요.";
  private static final String UNSTORABLE = "닉네임에 쓸 수 없는 문자가 있어요.";

  private static final String ORIGINAL = "원래닉네임";
  private static final String IMAGE_URL = "https://example.com/profile.png";

  /** 한글 20자. */
  private static final String HANGUL_20 = "가나다라마바사아자차카타파하가나다라마바";

  /** 이모지 20개: 코드 포인트 20, UTF-16 길이 40. ({@code @Size(max = 20)} 이었다면 거절됨) */
  private static final String EMOJI_20 = "😀".repeat(20);

  @Autowired private MockMvc mockMvc;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private JwtProvider jwtProvider;
  @Autowired private UserRepository userRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private MutableClock clock;

  private Long userId;

  @BeforeEach
  void setUp() {
    clock.setInstant(MutableClockConfig.NOW);
    userId = userRepository.save(User.create(ORIGINAL, IMAGE_URL)).getId();
  }

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  // ---- 헬퍼 ----

  private String bearer(Long id) {
    return "Bearer " + jwtProvider.issue(id).token();
  }

  private ResultActions getMe(Long id) throws Exception {
    return mockMvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, bearer(id)));
  }

  private ResultActions changeNickname(Long id, Object body) throws Exception {
    return changeNicknameRaw(id, objectMapper.writeValueAsString(body));
  }

  private ResultActions changeNicknameRaw(Long id, String json) throws Exception {
    return mockMvc.perform(
        patch(ME)
            .header(HttpHeaders.AUTHORIZATION, bearer(id))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json));
  }

  private String storedNickname() {
    return userRepository.findById(userId).orElseThrow().getNickname();
  }

  /** 400 VALIDATION_FAILED 이고 문구가 정확히 {@code message} 다. 프론트가 그대로 보여주므로 필드 이름 접두어가 없어야 한다. */
  private static void expectValidationFailed(ResultActions result, String message)
      throws Exception {
    result
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.message").value(message));
  }

  // ---- GET /me ----

  @Test
  @DisplayName("내 정보를 조회하면 id, 닉네임, 프로필 이미지를 돌려준다")
  void getMe_validToken_returnsMyProfile() throws Exception {
    // when
    ResultActions result = getMe(userId);

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(userId))
        .andExpect(jsonPath("$.nickname").value(ORIGINAL))
        .andExpect(jsonPath("$.profileImageUrl").value(IMAGE_URL));
  }

  @Test
  @DisplayName("다른 사용자의 토큰이면 그 사용자의 정보를 돌려준다 (토큰의 사용자 기준)")
  void getMe_otherUsersToken_returnsThatUser() throws Exception {
    // given
    Long otherId = userRepository.save(User.create("남")).getId();

    // when
    ResultActions result = getMe(otherId);

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(otherId))
        .andExpect(jsonPath("$.nickname").value("남"))
        .andExpect(jsonPath("$.profileImageUrl").isEmpty());
  }

  @Test
  @DisplayName("토큰 없이 조회하면 401 UNAUTHORIZED")
  void getMe_noToken_unauthorized() throws Exception {
    // when
    ResultActions result = mockMvc.perform(get(ME));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  // ---- PATCH /me ----

  @Test
  @DisplayName("닉네임을 바꾸면 바뀐 내 정보를 돌려주고 DB 에 저장된다")
  void changeNickname_valid_savedAndReturned() throws Exception {
    // when
    ResultActions result = changeNickname(userId, Map.of("nickname", "지각대장"));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(userId))
        .andExpect(jsonPath("$.nickname").value("지각대장"))
        .andExpect(jsonPath("$.profileImageUrl").value(IMAGE_URL));
    assertThat(storedNickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("바꾼 닉네임은 다음 조회에 보인다")
  void changeNickname_thenGetMe_showsNewNickname() throws Exception {
    // given
    changeNickname(userId, Map.of("nickname", "지각대장")).andExpect(status().isOk());

    // when
    ResultActions result = getMe(userId);

    // then
    result.andExpect(jsonPath("$.nickname").value("지각대장"));
  }

  @Test
  @DisplayName("앞뒤 공백을 지우고 저장한다")
  void changeNickname_surroundingSpaces_strippedAndSaved() throws Exception {
    // when
    ResultActions result = changeNickname(userId, Map.of("nickname", "  지각 대장  "));

    // then
    result.andExpect(status().isOk()).andExpect(jsonPath("$.nickname").value("지각 대장"));
    assertThat(storedNickname()).isEqualTo("지각 대장");
  }

  @Test
  @DisplayName("앞뒤의 BOM, NBSP, 폭 없는 공백을 지우고 저장한다")
  void changeNickname_surroundingInvisible_strippedAndSaved() throws Exception {
    // when
    ResultActions result =
        changeNickname(userId, Map.of("nickname", "\uFEFF\u00A0지각 대장\u200B"));

    // then
    result.andExpect(status().isOk()).andExpect(jsonPath("$.nickname").value("지각 대장"));
    assertThat(storedNickname()).isEqualTo("지각 대장");
  }

  @Test
  @DisplayName("한글 20자는 저장한다 (경계)")
  void changeNickname_twentyChars_saved() throws Exception {
    // when
    ResultActions result = changeNickname(userId, Map.of("nickname", HANGUL_20));

    // then
    result.andExpect(status().isOk());
    assertThat(storedNickname()).isEqualTo(HANGUL_20);
  }

  @Test
  @DisplayName("이모지 20개는 20자로 세어 DB VARCHAR(20)에 저장된다")
  void changeNickname_twentyEmojis_saved() throws Exception {
    // when
    ResultActions result = changeNickname(userId, Map.of("nickname", EMOJI_20));

    // then
    result.andExpect(status().isOk());
    assertThat(storedNickname()).isEqualTo(EMOJI_20);
  }

  @ParameterizedTest(name = "[{index}] \"{0}\"")
  @ValueSource(strings = {"", "   ", "　", "\u200B", "\u200B\u00A0\u3164"})
  @DisplayName("빈 값, 공백뿐, 보이지 않는 문자뿐이면 400 '닉네임을 입력해 주세요.' 이며 닉네임은 그대로다")
  void changeNickname_blankOrInvisible_requiredMessageAndUnchanged(String nickname)
      throws Exception {
    // when
    ResultActions result = changeNickname(userId, Map.of("nickname", nickname));

    // then
    expectValidationFailed(result, REQUIRED);
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @ParameterizedTest(name = "[{index}] \"{0}\"")
  @ValueSource(
      strings = {
        "가나다라마바사아자차카타파하가나다라마바사",
        "😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀😀"
      })
  @DisplayName("21자(한글/이모지)는 자르지 않고 400 '닉네임은 20자까지 쓸 수 있어요.' 이며 닉네임은 그대로다")
  void changeNickname_twentyOneChars_tooLongMessageAndUnchanged(String nickname)
      throws Exception {
    // when
    ResultActions result = changeNickname(userId, Map.of("nickname", nickname));

    // then
    expectValidationFailed(result, TOO_LONG);
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @Test
  @DisplayName("nickname 필드가 없으면 400 이며 닉네임은 그대로다")
  void changeNickname_missingField_badRequestAndUnchanged() throws Exception {
    // when
    ResultActions result = changeNicknameRaw(userId, "{}");

    // then
    expectValidationFailed(result, REQUIRED);
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @Test
  @DisplayName("nickname 이 null 이면 400 이며 닉네임은 그대로다")
  void changeNickname_nullNickname_badRequestAndUnchanged() throws Exception {
    // when
    ResultActions result = changeNicknameRaw(userId, "{\"nickname\":null}");

    // then
    expectValidationFailed(result, REQUIRED);
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @Test
  @DisplayName("NUL 문자가 든 닉네임은 500 이 아니라 400 이며 닉네임은 그대로다 (PostgreSQL 은 NUL 을 저장하지 못함)")
  void changeNickname_nulCharacter_badRequestAndUnchanged() throws Exception {
    // when
    ResultActions result = changeNicknameRaw(userId, "{\"nickname\":\"a\\u0000b\"}");

    // then
    expectValidationFailed(result, UNSTORABLE);
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @Test
  @DisplayName("짝이 맞지 않는 서로게이트가 든 닉네임은 400 이며 닉네임은 그대로다 (저장 값과 응답이 어긋나지 않게)")
  void changeNickname_loneSurrogate_badRequestAndUnchanged() throws Exception {
    // when
    ResultActions result = changeNicknameRaw(userId, "{\"nickname\":\"지각\\uD800대장\"}");

    // then
    expectValidationFailed(result, UNSTORABLE);
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @Test
  @DisplayName("한글 채움 문자로만 된 닉네임은 400 이며 닉네임은 그대로다")
  void changeNickname_hangulFillerOnly_badRequestAndUnchanged() throws Exception {
    // when
    ResultActions result = changeNickname(userId, Map.of("nickname", "\u3164\u3164\u3164"));

    // then
    expectValidationFailed(result, REQUIRED);
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @ValueSource(strings = {"{\"nickname\":", "{\"nickname\":[\"지각대장\"]}", "{\"nickname\":{}}"})
  @DisplayName("본문을 읽을 수 없으면(JSON 형식 오류, 배열·객체 값) 사유별 문구가 아니라 공통 문구로 400 이며 닉네임은 그대로다")
  void changeNickname_unreadableBody_commonMessageAndUnchanged(String json) throws Exception {
    // when
    ResultActions result = changeNicknameRaw(userId, json);

    // then
    expectValidationFailed(result, "입력값을 확인해 주세요.");
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @Test
  @DisplayName("토큰 없이 바꾸려 하면 401 이며 닉네임은 그대로다")
  void changeNickname_noToken_unauthorizedAndUnchanged() throws Exception {
    // when
    ResultActions result =
        mockMvc.perform(
            patch(ME).contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"남의닉네임\"}"));

    // then
    result
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    assertThat(storedNickname()).isEqualTo(ORIGINAL);
  }

  @Test
  @DisplayName("다른 사용자와 같은 닉네임도 허용한다 (중복 허용)")
  void changeNickname_sameAsOtherUser_allowed() throws Exception {
    // given
    userRepository.save(User.create("지각대장"));

    // when
    ResultActions result = changeNickname(userId, Map.of("nickname", "지각대장"));

    // then
    result.andExpect(status().isOk());
    assertThat(storedNickname()).isEqualTo("지각대장");
  }

  @Test
  @DisplayName("닉네임을 바꾸면 내 토큰의 사용자만 바뀌고 다른 사용자는 그대로다")
  void changeNickname_otherUserExists_otherUnchanged() throws Exception {
    // given
    Long otherId = userRepository.save(User.create("남")).getId();

    // when
    changeNickname(userId, Map.of("nickname", "지각대장")).andExpect(status().isOk());

    // then
    assertThat(userRepository.findById(otherId).orElseThrow().getNickname()).isEqualTo("남");
  }

  @Test
  @DisplayName("바꾼 닉네임이 그룹 멤버 목록에 보인다")
  void changeNickname_groupMember_reflectedInMemberList() throws Exception {
    // given: 내가 만든 그룹 (2026-12-04 19:00 KST, 서버 시각 2026-11-25 이후)
    Map<String, Object> group = new LinkedHashMap<>();
    group.put("name", "금요일 모임");
    group.put("placeName", "강남역 11번 출구");
    group.put("latitude", 37.4979);
    group.put("longitude", 127.0276);
    group.put("startDate", "2026-12-04");
    group.put("meetingTime", "19:00");
    group.put("graceMinutes", 5);
    group.put("absentAfterMinutes", 60);
    group.put("arrivalRadiusM", 200);
    group.put("fineType", "MONEY");
    group.put("fineAmount", 3000);
    String location =
        mockMvc
            .perform(
                post("/api/v1/meeting-groups")
                    .header(HttpHeaders.AUTHORIZATION, bearer(userId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(group)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getHeader(HttpHeaders.LOCATION);
    changeNickname(userId, Map.of("nickname", "지각대장")).andExpect(status().isOk());

    // when
    ResultActions result =
        mockMvc.perform(
            get(location + "/members").header(HttpHeaders.AUTHORIZATION, bearer(userId)));

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items[0].userId").value(userId))
        .andExpect(jsonPath("$.items[0].nickname").value("지각대장"));
  }
}
