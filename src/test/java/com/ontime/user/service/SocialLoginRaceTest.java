package com.ontime.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.ontime.TestcontainersConfiguration;
import com.ontime.support.DatabaseCleaner;
import com.ontime.user.domain.SocialAccount;
import com.ontime.user.domain.SocialProvider;
import com.ontime.user.domain.User;
import com.ontime.user.dto.SocialLoginResult;
import com.ontime.user.dto.SocialProfile;
import com.ontime.user.repository.SocialAccountRepository;
import com.ontime.user.repository.UserRepository;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 첫 로그인 경합에서 "진 쪽" 경로를 매번 재현한다. 동시 실행 테스트는 스케줄링에 따라 이 경로를 타지 않을 수도 있으므로, 첫 조회만
 * "없음"으로 바꿔(다른 요청이 그 사이에 가입한 상황) 유니크 제약 위반 → 롤백 → 재조회를 확정적으로 일으킨다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SocialLoginRaceTest {

  @Autowired private SocialLoginService socialLoginService;
  @Autowired private UserRepository userRepository;
  @MockitoSpyBean private SocialAccountRepository socialAccountRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  @Test
  @DisplayName("조회와 가입 사이에 다른 요청이 먼저 가입했으면, 내 가입은 사용자 행까지 롤백하고 먼저 가입한 사용자를 newUser=false 로 돌려준다")
  void login_lostRegistrationRace_returnsWinnerAndRollsBackOwnUser() {
    // given: 다른 요청이 이미 가입을 마쳤다
    User winner = userRepository.save(User.create("먼저가입"));
    socialAccountRepository.saveAndFlush(SocialAccount.link(winner, SocialProvider.KAKAO, "5005"));
    // 내 요청의 첫 조회는 그 가입 전에 일어나 "없음"을 봤다. 그 뒤 조회는 DB 의 실제 값을 읽는다.
    // (repository 는 인터페이스 프록시라 callRealMethod 를 쓸 수 없어 같은 조회를 JDBC 로 한다)
    doReturn(Optional.empty())
        .doAnswer(
            invocation ->
                jdbcTemplate
                    .queryForList(
                        "select user_id from social_accounts"
                            + " where provider = ? and provider_user_id = ?",
                        Long.class,
                        invocation.<SocialProvider>getArgument(0).name(),
                        invocation.<String>getArgument(1))
                    .stream()
                    .findFirst())
        .when(socialAccountRepository)
        .findUserIdByProviderAndProviderUserId(any(), anyString());

    // when
    SocialLoginResult result =
        socialLoginService.login(SocialProfile.of(SocialProvider.KAKAO, "5005", "나중가입", null));

    // then
    assertThat(result).isEqualTo(new SocialLoginResult(winner.getId(), false));
    assertThat(userRepository.findAll()).extracting(User::getNickname).containsExactly("먼저가입");
    assertThat(socialAccountRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("소셜 계정 유니크가 아닌 다른 무결성 위반은 경합으로 보지 않고 그대로 던지며, 만든 사용자 행은 롤백된다")
  void login_otherConstraintViolation_rethrowsAndRollsBack() {
    // given
    DataIntegrityViolationException other =
        new DataIntegrityViolationException(
            "other", new ConstraintViolationException("other", null, "some_other_constraint"));
    doThrow(other).when(socialAccountRepository).saveAndFlush(any());

    // when, then
    assertThatThrownBy(
            () ->
                socialLoginService.login(
                    SocialProfile.of(SocialProvider.KAKAO, "6006", "가입시도", null)))
        .isSameAs(other);
    assertThat(userRepository.count()).isZero();
  }

  @Test
  @DisplayName("유니크 위반 뒤 다시 조회해도 계정이 없으면 경합으로 덮지 않고 서버 오류로 끝난다")
  void login_uniqueViolationButNoAccountOnRetry_throwsIllegalState() {
    // given: 계정은 있지만 조회는 두 번 모두 "없음"을 본다
    User winner = userRepository.save(User.create("먼저가입"));
    socialAccountRepository.saveAndFlush(SocialAccount.link(winner, SocialProvider.KAKAO, "7007"));
    doReturn(Optional.empty())
        .when(socialAccountRepository)
        .findUserIdByProviderAndProviderUserId(any(), anyString());

    // when, then
    assertThatThrownBy(
            () ->
                socialLoginService.login(
                    SocialProfile.of(SocialProvider.KAKAO, "7007", "나중가입", null)))
        .isInstanceOf(IllegalStateException.class)
        .hasCauseInstanceOf(DataIntegrityViolationException.class);
    assertThat(userRepository.findAll()).extracting(User::getNickname).containsExactly("먼저가입");
  }
}
