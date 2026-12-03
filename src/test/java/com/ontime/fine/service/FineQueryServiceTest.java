package com.ontime.fine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.BDDMockito.given;

import com.ontime.fine.domain.ChargeReason;
import com.ontime.fine.domain.FineLedgerType;
import com.ontime.fine.dto.FineLedgerAggregate;
import com.ontime.fine.dto.FineSummaryResponse;
import com.ontime.fine.dto.MemberFineSummary;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.group.domain.ArrivalRule;
import com.ontime.group.domain.FineRule;
import com.ontime.group.domain.FineType;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.domain.GroupRole;
import com.ontime.group.domain.MeetingGroup;
import com.ontime.group.domain.Place;
import com.ontime.group.dto.GroupMemberSummary;
import com.ontime.group.service.GroupMemberService;
import com.ontime.group.service.GroupMembershipReader;
import com.ontime.user.domain.User;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class FineQueryServiceTest {

  private static final Long GROUP_ID = 1L;
  private static final Long OWNER_ID = 5L;
  private static final Instant NOW = Instant.parse("2026-11-25T03:00:00Z");

  @Mock private FineLedgerRepository fineLedgerRepository;
  @Mock private GroupMembershipReader groupMembershipReader;
  @Mock private GroupMemberService groupMemberService;
  @InjectMocks private FineQueryService fineQueryService;

  private static FineLedgerAggregate lateCharge(Long userId, String nickname) {
    return new FineLedgerAggregate(
        userId, nickname, null, FineLedgerType.CHARGE, ChargeReason.LATE, FineType.MONEY, false, 1L,
        3000L);
  }

  @Test
  @DisplayName("나간 사용자는 집계 행이 오는 순서와 상관없이 userId 오름차순으로 현재 멤버 뒤에 붙는다")
  void summary_formerMembers_orderedByUserIdRegardlessOfAggregateOrder() {
    // given: 집계 행을 userId 내림차순(17, 1)으로 준다. 17 과 1 은 HashMap 의 같은 버킷이라 HashMap/삽입 순서면 17, 1 이 된다
    MeetingGroup group =
        MeetingGroup.createOneTime(
            "금요일 모임",
            Place.of("강남역", 37.4979, 127.0276),
            LocalDate.of(2026, 12, 4),
            LocalTime.of(19, 0),
            ArrivalRule.of(5, 60, 200),
            FineRule.money(3000),
            NOW);
    given(groupMembershipReader.getMembership(OWNER_ID, GROUP_ID))
        .willReturn(GroupMember.owner(group, User.create("방장")));
    given(groupMemberService.listAllMembers(GROUP_ID))
        .willReturn(
            List.of(new GroupMemberSummary(100L, OWNER_ID, "방장", null, GroupRole.OWNER, NOW)));
    given(fineLedgerRepository.aggregateByGroupId(GROUP_ID))
        .willReturn(List.of(lateCharge(17L, "전멤버17"), lateCharge(1L, "전멤버1")));

    // when
    FineSummaryResponse response = fineQueryService.summary(OWNER_ID, GROUP_ID);

    // then
    assertThat(response.members())
        .extracting(MemberFineSummary::userId, MemberFineSummary::currentMember)
        .containsExactly(
            tuple(OWNER_ID, true),
            tuple(1L, false),
            tuple(17L, false));
    assertThat(response.members().get(1).chargedAmount()).isEqualTo(3000L);
  }
}
