package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ontime.global.auth.token.OneTimeTokenStore;
import com.ontime.global.auth.token.TokenType;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.FineType;
import com.ontime.meeting.config.MeetingEventProperties;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.MeetingDetailResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

/** 연결 순서: 토큰 → 멤버 재확인 → 연결 등록 → snapshot. 실제 HTTP 흐름은 {@code MeetingEventStreamTest} 가 본다. */
@ExtendWith(MockitoExtension.class)
class MeetingEventStreamServiceTest {

  private static final Long USER_ID = 10L;
  private static final Long MEETING_ID = 100L;
  // 회차 id 와 다른 값이어야 그룹 id 자리에 회차 id 를 넘기는 실수를 잡는다.
  private static final Long GROUP_ID = 1L;
  private static final String TICKET = "ticket";
  private static final Instant NOW = Instant.parse("2026-11-25T03:00:00Z");

  @Mock private MeetingService meetingService;
  @Mock private OneTimeTokenStore tokenStore;

  private MeetingEventHub hub;
  private MeetingEventStreamService service;

  @BeforeEach
  void setUp() {
    MeetingEventProperties properties =
        new MeetingEventProperties(
            Duration.ofSeconds(15), Duration.ofMinutes(30), Duration.ofSeconds(15));
    hub = new MeetingEventHub(JsonMapper.builder().build(), properties);
    service =
        new MeetingEventStreamService(
            meetingService, hub, tokenStore, properties, Clock.fixed(NOW, ZoneOffset.UTC));
  }

  private static MeetingDetailResponse snapshot() {
    return new MeetingDetailResponse(
        MEETING_ID,
        GROUP_ID,
        "금요일 모임",
        MeetingStatus.SCHEDULED,
        Instant.parse("2026-12-31T10:00:00Z"),
        "강남역",
        37.4979,
        127.0276,
        5,
        60,
        200,
        FineType.MONEY,
        3000,
        null,
        null,
        List.of());
  }

  private void givenValidTicket() {
    given(tokenStore.consume(TokenType.MEETING_EVENT_TICKET, "100", TICKET))
        .willReturn(Optional.of(USER_ID));
    given(meetingService.getGroupIdForMember(USER_ID, MEETING_ID)).willReturn(GROUP_ID);
  }

  @Test
  @DisplayName("snapshot 을 읽을 때 연결은 이미 등록돼 있다(그 사이 커밋된 변경을 놓치지 않음)")
  void connect_registersBeforeReadingSnapshot() {
    // given
    givenValidTicket();
    AtomicInteger countDuringSnapshot = new AtomicInteger(-1);
    given(meetingService.get(USER_ID, MEETING_ID))
        .willAnswer(
            invocation -> {
              countDuringSnapshot.set(hub.connectionCount(MEETING_ID));
              return snapshot();
            });

    // when
    service.connect(MEETING_ID, TICKET);

    // then
    assertThat(countDuringSnapshot.get()).isEqualTo(1);
    assertThat(hub.connectionCount(MEETING_ID)).isEqualTo(1);
  }

  @Test
  @DisplayName("등록 뒤 snapshot 을 읽다가 실패하면(그 사이 그룹을 나감) 연결을 지우고 그 에러를 던진다")
  void connect_snapshotReadFails_removesConnectionAndRethrows() {
    // given
    givenValidTicket();
    willThrow(new BusinessException(ErrorCode.NOT_GROUP_MEMBER))
        .given(meetingService)
        .get(USER_ID, MEETING_ID);

    // when, then
    assertThatThrownBy(() -> service.connect(MEETING_ID, TICKET))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.NOT_GROUP_MEMBER);
    assertThat(hub.connectionCount(MEETING_ID)).isZero();
  }

  @Test
  @DisplayName("토큰이 맞지 않으면 MEETING_EVENT_TICKET_INVALID 이고 회차·멤버 검사나 등록을 하지 않는다")
  void connect_invalidTicket_rejectedBeforeMembershipCheck() {
    // given
    given(tokenStore.consume(TokenType.MEETING_EVENT_TICKET, "100", TICKET))
        .willReturn(Optional.empty());

    // when, then
    assertThatThrownBy(() -> service.connect(MEETING_ID, TICKET))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.MEETING_EVENT_TICKET_INVALID);
    verify(meetingService, never()).getGroupIdForMember(anyLong(), anyLong());
    assertThat(hub.connectionCount(MEETING_ID)).isZero();
  }
}
