package com.ontime.group.controller;

import com.ontime.global.auth.LoginUser;
import com.ontime.global.common.CursorResponse;
import com.ontime.global.idempotency.Idempotent;
import com.ontime.group.dto.CreateMeetingGroupRequest;
import com.ontime.group.dto.MeetingGroupResponse;
import com.ontime.group.dto.MeetingGroupSummary;
import com.ontime.group.dto.UpdateMeetingGroupRequest;
import com.ontime.group.service.MeetingGroupService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Meeting Group", description = "약속 그룹")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/meeting-groups")
public class MeetingGroupController {

  private final MeetingGroupService meetingGroupService;

  @Operation(
      summary = "약속 그룹 생성",
      description =
          "요청한 사용자가 방장이 됩니다. type을 생략하면 일회성(ONE_TIME)입니다. 정기 모임(RECURRING)은"
              + " startDate~endDate(최대 90일) 안의 daysOfWeek마다 회차를 만듭니다.")
  @Idempotent
  @PostMapping
  public ResponseEntity<MeetingGroupResponse> create(
      @Parameter(hidden = true) @LoginUser Long userId,
      @Valid @RequestBody CreateMeetingGroupRequest request) {
    MeetingGroupResponse response = meetingGroupService.create(userId, request);
    return ResponseEntity.created(URI.create("/api/v1/meeting-groups/" + response.id()))
        .body(response);
  }

  @Operation(
      summary = "내가 속한 그룹 목록",
      description =
          "id 내림차순 커서 페이지네이션. 항목마다 다음 회차(시작 전 회차 중 약속 시각이 가장 이른 회차)의 id 와 약속 일시를"
              + " 담고, 시작 전 회차가 없으면 null 입니다.")
  @GetMapping
  public CursorResponse<MeetingGroupSummary> list(
      @Parameter(hidden = true) @LoginUser Long userId,
      @RequestParam(required = false) Long cursor,
      @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
    return meetingGroupService.list(userId, cursor, size);
  }

  @Operation(summary = "그룹 상세")
  @GetMapping("/{groupId}")
  public MeetingGroupResponse get(
      @Parameter(hidden = true) @LoginUser Long userId, @PathVariable Long groupId) {
    return meetingGroupService.get(userId, groupId);
  }

  @Operation(
      summary = "그룹 수정",
      description =
          "방장만 할 수 있습니다. 보낸 필드만 바꿉니다(이름, 장소, 유예/결석/반경, 벌금 규칙). 위도와 경도는 함께 보내야 합니다."
              + " 규칙은 바뀐 뒤의 전체 값으로 검사합니다. 바뀐 장소·규칙은 시작 전 회차(약속 시각이 서버 시각보다 뒤인"
              + " SCHEDULED)에만 반영하고, 이미 시작한 회차는 바꾸지 않습니다. 만나는 시각·날짜·요일은 바꿀 수 없습니다.")
  @PatchMapping("/{groupId}")
  public MeetingGroupResponse update(
      @Parameter(hidden = true) @LoginUser Long userId,
      @PathVariable Long groupId,
      @Valid @RequestBody UpdateMeetingGroupRequest request) {
    return meetingGroupService.update(userId, groupId, request);
  }

  @Operation(
      summary = "그룹 삭제",
      description =
          "방장만 할 수 있습니다. soft delete. 삭제된 그룹은 조회되지 않습니다. 진행 중인 회차(시작했고 아직 CLOSED가"
              + " 아닌 회차)가 있으면 409 GROUP_HAS_ONGOING_MEETING 입니다.")
  @DeleteMapping("/{groupId}")
  public ResponseEntity<Void> delete(
      @Parameter(hidden = true) @LoginUser Long userId, @PathVariable Long groupId) {
    meetingGroupService.delete(userId, groupId);
    return ResponseEntity.noContent().build();
  }
}
