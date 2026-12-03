package com.ontime.meeting.controller;

import com.ontime.global.auth.LoginUser;
import com.ontime.global.common.CursorResponse;
import com.ontime.meeting.domain.ExcuseRequestState;
import com.ontime.meeting.dto.CreateExcuseRequest;
import com.ontime.meeting.dto.ExcuseRequestResponse;
import com.ontime.meeting.service.ExcuseRequestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Excuse", description = "미리 빠지기 신청과 승인")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1")
public class ExcuseRequestController {

  private final ExcuseRequestService excuseRequestService;

  @Operation(
      summary = "빠지기 신청",
      description = "약속 24시간 전까지 신청할 수 있습니다. 방장이 승인하면 참석 상태가 EXCUSED가 됩니다. 본문은 생략할 수 있습니다.")
  @PostMapping("/meetings/{meetingId}/excuse-requests")
  @ResponseStatus(HttpStatus.CREATED)
  public ExcuseRequestResponse request(
      @Parameter(hidden = true) @LoginUser Long userId,
      @PathVariable Long meetingId,
      @Valid @RequestBody(required = false) CreateExcuseRequest request) {
    String reason = request == null ? null : request.reason();
    return excuseRequestService.request(userId, meetingId, reason);
  }

  @Operation(summary = "내 빠지기 신청 취소", description = "처리되지 않은 내 신청을 취소합니다. 약속 24시간 전까지 할 수 있습니다.")
  @DeleteMapping("/meetings/{meetingId}/excuse-requests/me")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void cancel(
      @Parameter(hidden = true) @LoginUser Long userId, @PathVariable Long meetingId) {
    excuseRequestService.cancel(userId, meetingId);
  }

  @Operation(summary = "빠지기 승인 (방장)", description = "약속 24시간 전까지 할 수 있습니다. 신청자의 참석 상태가 EXCUSED가 됩니다.")
  @PostMapping("/excuse-requests/{requestId}/approve")
  public ExcuseRequestResponse approve(
      @Parameter(hidden = true) @LoginUser Long userId, @PathVariable Long requestId) {
    return excuseRequestService.approve(userId, requestId);
  }

  @Operation(summary = "빠지기 거절 (방장)", description = "약속 24시간 전까지 할 수 있습니다.")
  @PostMapping("/excuse-requests/{requestId}/reject")
  public ExcuseRequestResponse reject(
      @Parameter(hidden = true) @LoginUser Long userId, @PathVariable Long requestId) {
    return excuseRequestService.reject(userId, requestId);
  }

  @Operation(
      summary = "그룹의 빠지기 신청 목록",
      description = "id 내림차순 커서 페이지네이션. status 로 거를 수 있습니다(EXPIRED = 마감까지 처리되지 않은 신청).")
  @GetMapping("/meeting-groups/{groupId}/excuse-requests")
  public CursorResponse<ExcuseRequestResponse> list(
      @Parameter(hidden = true) @LoginUser Long userId,
      @PathVariable Long groupId,
      @RequestParam(required = false) ExcuseRequestState status,
      @RequestParam(required = false) Long cursor,
      @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
    return excuseRequestService.list(userId, groupId, status, cursor, size);
  }
}
