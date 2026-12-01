package com.ontime.user.domain;

import com.ontime.global.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "users")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User extends BaseTimeEntity {

  public static final int NICKNAME_MAX_LENGTH = 20;
  public static final int PROFILE_IMAGE_URL_MAX_LENGTH = 255;

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = NICKNAME_MAX_LENGTH)
  private String nickname;

  @Column(length = PROFILE_IMAGE_URL_MAX_LENGTH)
  private String profileImageUrl;

  private User(String nickname, String profileImageUrl) {
    this.nickname = nickname;
    this.profileImageUrl = profileImageUrl;
  }

  public static User create(String nickname) {
    return new User(nickname, null);
  }

  /** 소셜 로그인으로 처음 가입한 사용자. 닉네임과 프로필 이미지는 제공자에서 받은 초깃값이다. */
  public static User create(String nickname, String profileImageUrl) {
    return new User(nickname, profileImageUrl);
  }
}
