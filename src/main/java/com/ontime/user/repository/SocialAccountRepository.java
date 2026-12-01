package com.ontime.user.repository;

import com.ontime.user.domain.SocialAccount;
import com.ontime.user.domain.SocialProvider;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SocialAccountRepository extends JpaRepository<SocialAccount, Long> {

  /** 소셜 계정에 연결된 사용자 id. 사용자 엔티티는 읽지 않는다. */
  @Query(
      """
      select s.user.id from SocialAccount s
      where s.provider = :provider and s.providerUserId = :providerUserId
      """)
  Optional<Long> findUserIdByProviderAndProviderUserId(
      @Param("provider") SocialProvider provider, @Param("providerUserId") String providerUserId);
}
