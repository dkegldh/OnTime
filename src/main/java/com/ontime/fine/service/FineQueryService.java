package com.ontime.fine.service;

import com.ontime.fine.domain.FineTally;
import com.ontime.fine.dto.FineLedgerAggregate;
import com.ontime.fine.dto.FineLedgerItem;
import com.ontime.fine.dto.FineSummaryResponse;
import com.ontime.fine.dto.MemberFineSummary;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.global.common.CursorResponse;
import com.ontime.group.domain.FineRule;
import com.ontime.group.dto.GroupMemberSummary;
import com.ontime.group.service.GroupMemberService;
import com.ontime.group.service.GroupMembershipReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 벌금 요약과 원장 내역 조회. 둘 다 그룹 멤버만 볼 수 있다. 그룹이 없거나 삭제됐으면 {@code GROUP_NOT_FOUND}, 멤버가 아니면(나간
 * 멤버 포함) {@code NOT_GROUP_MEMBER}.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FineQueryService {

  private final FineLedgerRepository fineLedgerRepository;
  private final GroupMembershipReader groupMembershipReader;
  private final GroupMemberService groupMemberService;

  /**
   * 사용자별 벌금 요약. 잔액은 저장하지 않고 원장 행으로 계산한다.
   *
   * <p>현재 멤버는 원장 행이 없어도 0으로 넣고(참여 순), 그 뒤에 원장 행이 남은 나간 사용자를 userId 순으로 넣는다. 요약 합계가 원장
   * 내역과 맞도록 나간 사용자도 뺄 수 없다.
   */
  public FineSummaryResponse summary(Long userId, Long groupId) {
    FineRule fineRule = groupMembershipReader.getMembership(userId, groupId).getGroup().getFineRule();

    Map<Long, FineTally> tallies = new LinkedHashMap<>();
    Map<Long, FineLedgerAggregate> formerInfo = new TreeMap<>();
    List<GroupMemberSummary> members = groupMemberService.listAllMembers(groupId);
    members.forEach(member -> tallies.put(member.userId(), new FineTally()));

    for (FineLedgerAggregate row : fineLedgerRepository.aggregateByGroupId(groupId)) {
      if (!tallies.containsKey(row.userId())) {
        formerInfo.putIfAbsent(row.userId(), row);
      }
      tallies
          .computeIfAbsent(row.userId(), id -> new FineTally())
          .add(
              row.type(),
              row.reason(),
              row.meetingFineType(),
              row.waived(),
              row.count(),
              row.amountSum());
    }

    List<MemberFineSummary> result = new ArrayList<>(tallies.size());
    for (GroupMemberSummary member : members) {
      result.add(
          MemberFineSummary.of(
              member.userId(),
              member.nickname(),
              member.profileImageUrl(),
              true,
              tallies.get(member.userId())));
    }
    // TreeMap 이라 userId 순이다
    for (FineLedgerAggregate former : formerInfo.values()) {
      result.add(
          MemberFineSummary.of(
              former.userId(),
              former.nickname(),
              former.profileImageUrl(),
              false,
              tallies.get(former.userId())));
    }
    return new FineSummaryResponse(
        fineRule.getFineType(), fineRule.getPenaltyText(), List.copyOf(result));
  }

  /**
   * 원장 내역. id 내림차순(최신순) 커서 페이지네이션이고, {@code targetUserId} 가 있으면 그 사용자의 행만 준다. (나간 사용자도
   * 조회할 수 있다)
   */
  public CursorResponse<FineLedgerItem> ledger(
      Long userId, Long groupId, Long targetUserId, Long cursor, int size) {
    groupMembershipReader.getMembership(userId, groupId);
    List<FineLedgerItem> fetched =
        fineLedgerRepository.findPageByGroupId(groupId, targetUserId, cursor, Limit.of(size + 1));
    return CursorResponse.of(fetched, size, FineLedgerItem::id);
  }
}
