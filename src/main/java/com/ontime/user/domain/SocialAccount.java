package com.ontime.user.domain;

import com.ontime.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 사용자와 연결된 소셜 계정. 제공자의 사용자 식별자로 같은 사용자를 다시 찾는다. */
@Getter
@Entity
@Table(
    name = "social_accounts",
    uniqueConstraints =
        @UniqueConstraint(
            name = SocialAccount.UNIQUE_PROVIDER_USER,
            columnNames = {"provider", "provider_user_id"}),
    indexes = @Index(name = "idx_social_accounts_user", columnList = "user_id"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SocialAccount extends BaseTimeEntity {

  /** (provider, provider_user_id) 유니크 제약 이름. 이 제약 위반은 "같은 소셜 계정의 첫 로그인이 동시에 들어옴"이다. */
  public static final String UNIQUE_PROVIDER_USER = "uk_social_accounts_provider_user";

  /** 제공자 사용자 식별자 최대 길이. 구글 {@code sub} 는 최대 255자(OIDC), 카카오 {@code id} 는 숫자다. */
  public static final int PROVIDER_USER_ID_MAX_LENGTH = 255;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false)
  private User user;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private SocialProvider provider;

  @Column(name = "provider_user_id", nullable = false, length = PROVIDER_USER_ID_MAX_LENGTH)
  private String providerUserId;

  private SocialAccount(User user, SocialProvider provider, String providerUserId) {
    this.user = user;
    this.provider = provider;
    this.providerUserId = providerUserId;
  }

  public static SocialAccount link(User user, SocialProvider provider, String providerUserId) {
    return new SocialAccount(user, provider, providerUserId);
  }
}
