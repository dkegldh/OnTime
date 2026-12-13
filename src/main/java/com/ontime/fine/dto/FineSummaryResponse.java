package com.ontime.fine.dto;

import com.ontime.group.domain.FineType;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 그룹의 벌금 요약.
 *
 * @param fineType 그룹의 현재 벌금 유형
 * @param penaltyText 그룹의 현재 벌칙 문구. MONEY 면 null
 * @param members 현재 멤버(참여 순), 그 뒤 원장 행이 남은 나간 사용자(userId 순)
 */
public record FineSummaryResponse(
    FineType fineType, @Nullable String penaltyText, List<MemberFineSummary> members) {}
