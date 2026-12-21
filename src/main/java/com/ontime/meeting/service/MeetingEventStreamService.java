package com.ontime.meeting.service;

import com.ontime.global.auth.token.OneTimeTokenStore;
import com.ontime.global.auth.token.TokenType;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.meeting.config.MeetingEventProperties;
import com.ontime.meeting.domain.MeetingStatus;
import com.ontime.meeting.dto.MeetingDetailResponse;
import com.ontime.meeting.dto.MeetingEventTicketResponse;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 회차 실시간 상태(SSE) 연결: 연결 토큰 발급과 연결.
 *
 * <p>클래스에 {@code @Transactional} 을 붙이지 않는다. 연결은 길게 열려 있으므로 트랜잭션(DB 커넥션)을 잡으면 안 된다. DB 는
 * {@link MeetingService} 의 읽기 메서드가 각자 짧은 트랜잭션으로 읽는다. 토큰은 Redis({@link OneTimeTokenStore})에 둔다.
 */
@Service
@RequiredArgsConstructor
public class MeetingEventStreamService {

  private final MeetingService meetingService;
  private final MeetingEventHub hub;
  private final OneTimeTokenStore tokenStore;
  private final MeetingEventProperties properties;
  private final Clock clock;

  /**
   * 회차 하나와 사용자 한 명에 묶인 1회용 연결 토큰을 발급한다. 검사는 회차 상세와 같다: 없는 회차나 삭제된 그룹의 회차는 {@code
   * MEETING_NOT_FOUND}, 그룹 멤버가 아니면 {@code NOT_GROUP_MEMBER}.
   */
  public MeetingEventTicketResponse issueTicket(Long userId, Long meetingId) {
    meetingService.getGroupIdForMember(userId, meetingId);
    String ticket =
        tokenStore.issue(
            TokenType.MEETING_EVENT_TICKET, scope(meetingId), userId, properties.ticketTtl());
    return new MeetingEventTicketResponse(ticket, Instant.now(clock).plus(properties.ticketTtl()));
  }

  /**
   * 토큰을 꺼내(한 번만) 연결한다. 없거나, 이미 썼거나, 만료됐거나, 다른 회차의 토큰이면 {@code MEETING_EVENT_TICKET_INVALID}.
   * 토큰을 꺼낸 뒤 회차와 멤버를 다시 검사한다(발급 뒤 그룹을 나갔거나 그룹이 삭제됐을 수 있음).
   *
   * <p>연결을 먼저 등록해 이벤트를 받기 시작한 뒤 {@code snapshot} 을 읽는다. 순서가 반대면 읽은 뒤 등록 전에 커밋된 변경이
   * 빠진다. 이미 끝난(CLOSED) 회차는 {@code snapshot} 만 보내고 닫는다.
   */
  public SseEmitter connect(Long meetingId, String ticket) {
    Long userId =
        tokenStore
            .consume(TokenType.MEETING_EVENT_TICKET, scope(meetingId), ticket)
            .orElseThrow(() -> new BusinessException(ErrorCode.MEETING_EVENT_TICKET_INVALID));
    Long groupId = meetingService.getGroupIdForMember(userId, meetingId);
    SseEmitter emitter = new SseEmitter(properties.connectionTimeout().toMillis());
    MeetingEventHub.Connection connection = hub.register(meetingId, groupId, emitter);
    MeetingDetailResponse snapshot;
    try {
      snapshot = meetingService.get(userId, meetingId);
    } catch (RuntimeException e) {
      // 등록과 snapshot 사이에 그룹을 나갔거나 그룹이 삭제됨. 연결을 지우고 에러 응답으로 끝낸다.
      hub.remove(connection);
      throw e;
    }
    connection.start(snapshot, snapshot.status() == MeetingStatus.CLOSED);
    return emitter;
  }

  private static String scope(Long meetingId) {
    return String.valueOf(meetingId);
  }
}
