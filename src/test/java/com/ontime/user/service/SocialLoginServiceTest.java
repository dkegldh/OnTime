package com.ontime.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ontime.TestcontainersConfiguration;
import com.ontime.support.DatabaseCleaner;
import com.ontime.user.domain.SocialAccount;
import com.ontime.user.domain.SocialProvider;
import com.ontime.user.domain.User;
import com.ontime.user.dto.SocialLoginResult;
import com.ontime.user.dto.SocialProfile;
import com.ontime.user.repository.SocialAccountRepository;
import com.ontime.user.repository.UserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * 소셜 로그인 가입/재로그인 통합 테스트. 동시 첫 로그인 경합을 재현하려고 스레드마다 별도 트랜잭션이어야 하므로 클래스에 {@code
 * @Transactional} 을 붙이지 않고 {@code @AfterEach} 에서 정리한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(
    properties = "spring.datasource.hikari.maximum-pool-size=" + SocialLoginServiceTest.POOL_SIZE)
class SocialLoginServiceTest {

  /**
   * 커넥션 풀을 동시 요청 수보다 작게 고정한다. 요청 하나가 커넥션을 둘 이상 쥐면(트랜잭션 밖 조회가 커넥션을 쥔 채 가입 트랜잭션이 하나
   * 더 요구) 동시 첫 로그인 테스트가 풀 고갈로 멈춰 실패한다. 풀 기본값이 바뀌어도 이 회귀를 잡도록 명시한다.
   */
  static final int POOL_SIZE = 5;

  private static final int THREADS = 10;

  @Autowired private SocialLoginService socialLoginService;
  @Autowired private UserRepository userRepository;
  @Autowired private SocialAccountRepository socialAccountRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  @AfterEach
  void tearDown() {
    DatabaseCleaner.truncateAll(jdbcTemplate);
  }

  private static SocialProfile kakao(String id, String nickname, String imageUrl) {
    return SocialProfile.of(SocialProvider.KAKAO, id, nickname, imageUrl);
  }

  @Test
  @DisplayName("제공자 닉네임에 NUL 이 있어도 가입에 성공하고, NUL 을 지운 닉네임으로 저장한다")
  void login_nicknameWithNul_signsUpWithNulRemoved() {
    // when
    SocialLoginResult result = socialLoginService.login(kakao("2001", "지각\u0000대장", null));

    // then
    assertThat(result.newUser()).isTrue();
    assertThat(userRepository.findById(result.userId()).orElseThrow().getNickname())
        .isEqualTo("지각대장");
  }

  @Test
  @DisplayName("NUL 닉네임으로 가입한 계정은 다시 로그인하면 같은 사용자로 로그인된다 (계속 실패하지 않음)")
  void login_nicknameWithNulTwice_secondLoginFindsSameUser() {
    // given
    Long firstUserId = socialLoginService.login(kakao("2002", "a\u0000b", null)).userId();

    // when
    SocialLoginResult second = socialLoginService.login(kakao("2002", "a\u0000b", null));

    // then
    assertThat(second.newUser()).isFalse();
    assertThat(second.userId()).isEqualTo(firstUserId);
  }

  @Test
  @DisplayName("처음 보는 소셜 계정이면 제공자 닉네임·이미지로 사용자와 소셜 계정을 만들고 newUser=true")
  void login_firstTime_createsUserAndAccount() {
    // when
    SocialLoginResult result =
        socialLoginService.login(kakao("1001", "카카오친구", "https://k.kakaocdn.net/a.jpg"));

    // then
    assertThat(result.newUser()).isTrue();
    User user = userRepository.findById(result.userId()).orElseThrow();
    assertThat(user.getNickname()).isEqualTo("카카오친구");
    assertThat(user.getProfileImageUrl()).isEqualTo("https://k.kakaocdn.net/a.jpg");
    assertThat(
            socialAccountRepository.findUserIdByProviderAndProviderUserId(
                SocialProvider.KAKAO, "1001"))
        .contains(result.userId());
  }

  @Test
  @DisplayName("같은 소셜 계정으로 다시 로그인하면 같은 사용자, newUser=false, 사용자·계정 행이 늘지 않는다")
  void login_again_returnsSameUserWithoutCreating() {
    // given
    Long userId = socialLoginService.login(kakao("1001", "처음닉", null)).userId();

    // when
    SocialLoginResult result = socialLoginService.login(kakao("1001", "처음닉", null));

    // then
    assertThat(result).isEqualTo(new SocialLoginResult(userId, false));
    assertThat(userRepository.count()).isEqualTo(1);
    assertThat(socialAccountRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("다시 로그인할 때 제공자 닉네임·이미지가 바뀌었어도 저장된 사용자 값을 덮어쓰지 않는다")
  void login_againWithChangedProfile_keepsStoredProfile() {
    // given
    Long userId =
        socialLoginService.login(kakao("1001", "처음닉", "https://k.kakaocdn.net/old.jpg")).userId();

    // when
    socialLoginService.login(kakao("1001", "바뀐닉", "https://k.kakaocdn.net/new.jpg"));

    // then
    User user = userRepository.findById(userId).orElseThrow();
    assertThat(user.getNickname()).isEqualTo("처음닉");
    assertThat(user.getProfileImageUrl()).isEqualTo("https://k.kakaocdn.net/old.jpg");
  }

  @Test
  @DisplayName("식별자가 같아도 제공자가 다르면 다른 사용자다")
  void login_sameIdDifferentProvider_differentUsers() {
    // given
    Long kakaoUserId = socialLoginService.login(kakao("1001", "카카오", null)).userId();

    // when
    SocialLoginResult google =
        socialLoginService.login(SocialProfile.of(SocialProvider.GOOGLE, "1001", "구글", null));

    // then
    assertThat(google.newUser()).isTrue();
    assertThat(google.userId()).isNotEqualTo(kakaoUserId);
    assertThat(userRepository.count()).isEqualTo(2);
  }

  @Test
  @DisplayName("같은 제공자라도 식별자가 다르면 다른 사용자다")
  void login_sameProviderDifferentId_differentUsers() {
    // given
    Long firstUserId = socialLoginService.login(kakao("1001", "첫째", null)).userId();

    // when
    SocialLoginResult second = socialLoginService.login(kakao("1002", "둘째", null));

    // then
    assertThat(second.newUser()).isTrue();
    assertThat(second.userId()).isNotEqualTo(firstUserId);
    assertThat(userRepository.count()).isEqualTo(2);
  }

  @Test
  @DisplayName("경계 길이(이모지 닉네임 20자, 이미지 URL 255자, 식별자 255자)로 가입해도 DB 컬럼에 그대로 저장된다")
  void login_boundaryLengthProfile_persists() {
    // given
    String nickname = "😀".repeat(20);
    String imageUrl = "https://img.example.com/" + "a".repeat(255 - 24);
    String providerUserId = "9".repeat(255);

    // when
    SocialLoginResult result =
        socialLoginService.login(
            SocialProfile.of(SocialProvider.GOOGLE, providerUserId, nickname, imageUrl));

    // then
    User user = userRepository.findById(result.userId()).orElseThrow();
    assertThat(user.getNickname()).isEqualTo(nickname);
    assertThat(user.getProfileImageUrl()).isEqualTo(imageUrl).hasSize(255);
    assertThat(
            socialAccountRepository.findUserIdByProviderAndProviderUserId(
                SocialProvider.GOOGLE, providerUserId))
        .contains(result.userId());
  }

  @Test
  @DisplayName("같은 소셜 계정의 첫 로그인이 동시에 10번 와도 모두 같은 사용자로 성공하고, 새 사용자는 1번만 만든다")
  void login_concurrentFirstLogin_singleUser() throws Exception {
    // when
    List<Object> results = runConcurrently(() -> socialLoginService.login(kakao("2002", "동시", null)));

    // then: 예외 없이 모두 성공
    assertThat(results).hasSize(THREADS).allMatch(SocialLoginResult.class::isInstance);
    List<SocialLoginResult> logins =
        results.stream().map(SocialLoginResult.class::cast).toList();
    assertThat(logins).extracting(SocialLoginResult::userId).containsOnly(logins.get(0).userId());
    assertThat(logins).filteredOn(SocialLoginResult::newUser).hasSize(1);
    // 가입 경합에서 진 쪽의 사용자 행도 롤백된다
    assertThat(userRepository.count()).isEqualTo(1);
    assertThat(socialAccountRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("같은 (provider, provider_user_id) 소셜 계정을 두 번 저장하면 DB 유니크 제약이 막는다")
  void save_duplicateProviderUser_rejectedByConstraint() {
    // given
    User first = userRepository.save(User.create("첫째"));
    User second = userRepository.save(User.create("둘째"));
    socialAccountRepository.saveAndFlush(SocialAccount.link(first, SocialProvider.KAKAO, "3003"));

    // when, then
    assertThatThrownBy(
            () ->
                socialAccountRepository.saveAndFlush(
                    SocialAccount.link(second, SocialProvider.KAKAO, "3003")))
        .isInstanceOf(DataIntegrityViolationException.class)
        .satisfies(
            e -> assertThat(constraintNameOf(e)).isEqualTo(SocialAccount.UNIQUE_PROVIDER_USER));
    assertThat(socialAccountRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("provider 컬럼은 GOOGLE, KAKAO 외의 값을 CHECK 제약으로 막는다")
  void insert_unknownProvider_rejectedByCheckConstraint() {
    // given
    Long userId = userRepository.save(User.create("사용자")).getId();

    // when, then
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "insert into social_accounts (user_id, provider, provider_user_id, created_at,"
                        + " updated_at) values (?, 'NAVER', '1', now(), now())",
                    userId))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("social_accounts_provider_check");
    assertThat(socialAccountRepository.count()).isZero();
  }

  private static String constraintNameOf(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof ConstraintViolationException cve) {
        return cve.getConstraintName();
      }
    }
    return null;
  }

  /** 같은 작업을 THREADS 개 스레드에서 동시에 시작하고, 결과(성공 값 또는 예외)를 모은다. */
  private List<Object> runConcurrently(Callable<?> task) throws Exception {
    ExecutorService executor = Executors.newFixedThreadPool(THREADS);
    CountDownLatch ready = new CountDownLatch(THREADS);
    CountDownLatch start = new CountDownLatch(1);
    List<Object> results = new CopyOnWriteArrayList<>();
    List<Future<?>> futures = new ArrayList<>();
    for (int i = 0; i < THREADS; i++) {
      futures.add(
          executor.submit(
              () -> {
                ready.countDown();
                start.await();
                try {
                  results.add(task.call());
                } catch (Exception e) {
                  results.add(e);
                }
                return null;
              }));
    }
    ready.await();
    start.countDown();
    for (Future<?> future : futures) {
      future.get(30, TimeUnit.SECONDS);
    }
    executor.shutdown();
    return results;
  }
}
