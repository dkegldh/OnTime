package com.ontime.user.service;

import com.ontime.user.domain.SocialAccount;
import com.ontime.user.domain.User;
import com.ontime.user.dto.SocialLoginResult;
import com.ontime.user.dto.SocialProfile;
import com.ontime.user.repository.SocialAccountRepository;
import com.ontime.user.repository.UserRepository;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 소셜 계정으로 사용자를 찾고, 처음이면 사용자와 소셜 계정을 만든다. */
@Service
@Transactional(readOnly = true)
public class SocialLoginService {

  private final SocialAccountRepository socialAccountRepository;
  private final UserRepository userRepository;
  private final TransactionTemplate writeTransaction;

  public SocialLoginService(
      SocialAccountRepository socialAccountRepository,
      UserRepository userRepository,
      PlatformTransactionManager transactionManager) {
    this.socialAccountRepository = socialAccountRepository;
    this.userRepository = userRepository;
    this.writeTransaction = new TransactionTemplate(transactionManager);
  }

  /**
   * 소셜 계정에 연결된 사용자를 돌려준다. 처음 보는 계정이면 제공자의 닉네임과 프로필 이미지를 초깃값으로 사용자를 만든다. 이미 있는
   * 사용자의 닉네임과 프로필은 바꾸지 않는다.
   *
   * <p>같은 계정의 첫 로그인이 동시에 오면 둘 다 "없음"을 보고 가입을 시도할 수 있다. 최종 방어는 (provider,
   * provider_user_id) 유니크 제약이고, 진 쪽은 자기 트랜잭션(사용자 행 포함)을 롤백한 뒤 이긴 쪽이 만든 사용자를 다시 조회해
   * 돌려준다. PostgreSQL 은 제약 위반 뒤 같은 트랜잭션에서 더 조회할 수 없으므로, 가입과 재조회를 별도 트랜잭션으로 나눈다. 그래서 이
   * 메서드 자체는 트랜잭션 밖에서 돈다.
   */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public SocialLoginResult login(SocialProfile profile) {
    Optional<Long> existing = findUserId(profile);
    if (existing.isPresent()) {
      return new SocialLoginResult(existing.get(), false);
    }
    try {
      Long userId = writeTransaction.execute(status -> register(profile));
      return new SocialLoginResult(userId, true);
    } catch (DataIntegrityViolationException e) {
      if (!violates(e, SocialAccount.UNIQUE_PROVIDER_USER)) {
        throw e;
      }
      Long userId =
          findUserId(profile)
              .orElseThrow(
                  () -> new IllegalStateException("소셜 계정 유니크 제약 위반 뒤 다시 조회했지만 계정이 없습니다.", e));
      return new SocialLoginResult(userId, false);
    }
  }

  private Optional<Long> findUserId(SocialProfile profile) {
    return socialAccountRepository.findUserIdByProviderAndProviderUserId(
        profile.provider(), profile.providerUserId());
  }

  private Long register(SocialProfile profile) {
    User user = userRepository.save(User.create(profile.nickname(), profile.profileImageUrl()));
    // 제약 위반을 이 트랜잭션 안에서 DataIntegrityViolationException 으로 받으려고 바로 flush 한다.
    socialAccountRepository.saveAndFlush(
        SocialAccount.link(user, profile.provider(), profile.providerUserId()));
    return user.getId();
  }

  /** 이 예외가 {@code constraintName} 제약 위반 때문인지 본다. */
  private static boolean violates(DataIntegrityViolationException e, String constraintName) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof ConstraintViolationException cve
          && constraintName.equalsIgnoreCase(cve.getConstraintName())) {
        return true;
      }
    }
    return false;
  }
}
