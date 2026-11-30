package com.ontime.fine.controller;

import com.ontime.fine.dto.FineLedgerItem;
import com.ontime.fine.dto.FineSummaryResponse;
import com.ontime.fine.service.FineQueryService;
import com.ontime.global.auth.LoginUser;
import com.ontime.global.common.CursorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Fine", description = "벌금 요약과 원장 내역")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/meeting-groups/{groupId}")
public class FineController {

  private final FineQueryService fineQueryService;

  @Operation(
      summary = "벌금 요약",
      description =
          "사용자별 지각/결석 횟수, 부과·면제·납부 금액과 잔액(부과 − 면제 − 납부). 벌칙(TEXT) 회차는 결석 1건을 벌칙 2회로"
              + " 셉니다. 현재 멤버 전원과, 원장 기록이 남은 나간 사용자를 포함합니다.")
  @GetMapping("/fine-summary")
  public FineSummaryResponse summary(
      @Parameter(hidden = true) @LoginUser Long userId, @PathVariable Long groupId) {
    return fineQueryService.summary(userId, groupId);
  }

  @Operation(
      summary = "벌금 원장 내역",
      description = "id 내림차순(최신순) 커서 페이지네이션. userId 를 주면 그 사용자의 기록만 줍니다.")
  @GetMapping("/fine-ledger")
  public CursorResponse<FineLedgerItem> ledger(
      @Parameter(hidden = true) @LoginUser Long userId,
      @PathVariable Long groupId,
      @RequestParam(name = "userId", required = false) Long targetUserId,
      @RequestParam(required = false) Long cursor,
      @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
    return fineQueryService.ledger(userId, groupId, targetUserId, cursor, size);
  }
}
