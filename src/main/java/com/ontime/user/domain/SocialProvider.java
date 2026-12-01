package com.ontime.user.domain;

/** 소셜 로그인 제공자. DB에는 이름 그대로(VARCHAR + CHECK) 저장한다. */
public enum SocialProvider {
  GOOGLE,
  KAKAO
}
