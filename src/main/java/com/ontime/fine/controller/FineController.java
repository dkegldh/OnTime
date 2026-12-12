package com.ontime.fine.controller;

import com.ontime.fine.dto.FineLedgerItem;
import com.ontime.fine.dto.FineSummaryResponse;
import com.ontime.fine.dto.RecordPaymentRequest;
import com.ontime.fine.service.FineCommandService;
import com.ontime.fine.service.FineQueryService;
import com.ontime.global.auth.LoginUser;
import com.ontime.global.common.CursorResponse;
import com.ontime.global.idempotency.Idempotent;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Fine", description = "벌금 요약, 원장 내역, 면제와 납부 기록")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/meeting-groups/{groupId}")
public class FineController {

  private final FineQueryService fineQueryService;
  private final FineCommandService fineCommandService;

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

  @Operation(
      summary = "벌금 면제 (방장)",
      description =
          "지각/결석 부과(CHARGE) 하나를 전액 면제합니다. 원래 기록은 남고 면제 기록이 추가됩니다. 면제된 부과는 요약의 횟수에서"
              + " 빠집니다. 이미 납부해 잔액이 면제 금액보다 적으면 면제할 수 없습니다.")
  @PostMapping("/fine-ledger/{ledgerId}/waive")
  @ResponseStatus(HttpStatus.CREATED)
  public FineLedgerItem waive(
      @Parameter(hidden = true) @LoginUser Long userId,
      @PathVariable Long groupId,
      @PathVariable Long ledgerId) {
    return fineCommandService.waive(userId, groupId, ledgerId);
  }

  @Operation(
      summary = "납부 기록 (방장)",
      description =
          "멤버에게서 받은 돈을 기록합니다(실제 결제 아님). 1원부터 그 멤버의 현재 잔액까지 기록할 수 있습니다. 그룹을 나간 사용자도"
              + " 잔액이 남아 있으면 기록할 수 있습니다.")
  @Idempotent
  @PostMapping("/fine-ledger/payments")
  @ResponseStatus(HttpStatus.CREATED)
  public FineLedgerItem recordPayment(
      @Parameter(hidden = true) @LoginUser Long userId,
      @PathVariable Long groupId,
      @Valid @RequestBody RecordPaymentRequest request) {
    return fineCommandService.recordPayment(
        userId, groupId, request.userId(), request.amount());
  }
}
