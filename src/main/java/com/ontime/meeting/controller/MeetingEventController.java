package com.ontime.meeting.controller;

import com.ontime.global.auth.LoginUser;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.global.error.ErrorResponse;
import com.ontime.meeting.dto.MeetingEventTicketResponse;
import com.ontime.meeting.service.MeetingEventStreamService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "Meeting", description = "회차와 멤버별 참석 상태")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/meetings/{meetingId}")
public class MeetingEventController {

  private final MeetingEventStreamService meetingEventStreamService;

  @Operation(
      summary = "실시간 상태 연결 토큰 발급",
      description =
          "회차 실시간 상태(SSE) 연결에 쓸 1회용 토큰을 발급합니다. 회차 하나와 요청자에 묶이고, 15초 안에 한 번만 쓸 수 있습니다."
              + " 연결이 끊기면 새 토큰을 받아 다시 연결합니다.")
  @ResponseStatus(HttpStatus.CREATED)
  @PostMapping("/event-tickets")
  public MeetingEventTicketResponse issueTicket(
      @Parameter(hidden = true) @LoginUser Long userId, @PathVariable Long meetingId) {
    return meetingEventStreamService.issueTicket(userId, meetingId);
  }

  @Operation(
      summary = "실시간 상태 (SSE)",
      description =
          "Authorization 헤더 없이 연결 토큰으로 연결합니다(브라우저 EventSource 는 헤더를 붙일 수 없음). 이벤트: snapshot(연결"
              + " 직후 회차 상세), attendance(바뀐 참석 행), meeting(회차 상태, CLOSED 뒤 서버가 닫음), resync(다시 연결해야"
              + " 함). 15초마다 하트비트 주석 줄을 보냅니다.")
  @ApiResponse(
      responseCode = "200",
      description = "SSE 스트림",
      content =
          @Content(
              mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
              schema = @Schema(type = "string")))
  @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public SseEmitter stream(
      @PathVariable Long meetingId, @RequestParam(required = false) String ticket) {
    return meetingEventStreamService.connect(meetingId, ticket);
  }

  /**
   * 이 컨트롤러의 {@code BusinessException} 응답. 형식은 {@code GlobalExceptionHandler} 와 같고, Content-Type 을 JSON 으로
   * 정해 둔다.
   *
   * <p>스트림 요청은 {@code Accept: text/event-stream} 이라, 정해 두지 않으면 JSON 에러 본문이 Accept 와 맞지 않아 쓰이지 못하고
   * {@code /error} 로 넘어가 403 빈 응답이 된다. Content-Type 이 정해진 응답은 Accept 협상을 하지 않는다.
   */
  @ExceptionHandler(BusinessException.class)
  public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
    ErrorCode code = e.getErrorCode();
    return ResponseEntity.status(code.getStatus())
        .contentType(MediaType.APPLICATION_JSON)
        .body(new ErrorResponse(code.name(), e.getMessage()));
  }
}
