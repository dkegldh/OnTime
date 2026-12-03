package com.ontime.fine.service;

import com.ontime.fine.domain.FineLedger;
import com.ontime.fine.dto.FineLedgerItem;
import com.ontime.fine.repository.FineLedgerRepository;
import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.service.GroupMembershipReader;
import com.ontime.user.service.UserService;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 벌금 면제와 납부 기록. 방장만 기록한다. 원장은 append-only 라 행을 추가할 뿐 기존 행을 바꾸지 않는다.
 *
 * <p>잔액({@code CHARGE 합 − WAIVE 합 − PAYMENT 합})은 항상 0 이상이다. 잔액 검사와 저장 사이에 같은 사용자의 다른 기록이 끼어들면
 * 둘 다 검사를 통과해 음수가 될 수 있으므로, 권한 검사 뒤 그룹 행을 잠가({@code SELECT ... FOR NO KEY UPDATE}) 같은 그룹의
 * 면제·납부를 하나씩 진행한다. (스케줄러의 부과는 잔액을 늘리기만 하므로 잠그지 않는다)
 *
 * <p>잠금을 기다린 요청이 앞 요청의 커밋을 보는 것은 PostgreSQL 기본 격리 수준 READ COMMITTED 가 문장마다 새 스냅샷을 잡기
 * 때문이다. REPEATABLE READ 이상으로 올리면 이 방어가 바뀌므로 다시 검토해야 한다.
 *
 * <p>검사 순서: 그룹({@code GROUP_NOT_FOUND}) → 멤버({@code NOT_GROUP_MEMBER}) → 방장({@code OWNER_ONLY}) → 대상 → 상태
 * → 잔액. 거절된 요청은 원장에 아무것도 남기지 않는다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FineCommandService {

  private final FineLedgerRepository fineLedgerRepository;
  private final GroupMembershipReader groupMembershipReader;
  private final UserService userService;
  private final Clock clock;

  /**
   * CHARGE 를 전액 면제한다. 면제된 CHARGE 는 요약의 횟수에서 빠진다.
   *
   * <p>없거나 다른 그룹의 행이면 {@code FINE_LEDGER_NOT_FOUND}, CHARGE 가 아니면 {@code INVALID_STATE}, 이미 면제됐으면
   * {@code ALREADY_WAIVED}, 면제 금액이 그 사용자의 현재 잔액보다 크면(이미 납부 기록이 있음) {@code WAIVE_EXCEEDS_BALANCE}.
   * 그룹 잠금이 동시 면제를 막지만, 마지막 방어로 부분 유니크 인덱스 위반도 {@code ALREADY_WAIVED} 로 응답한다.
   */
  @Transactional
  public FineLedgerItem waive(Long userId, Long groupId, Long ledgerId) {
    validateOwnerLockingGroup(userId, groupId);
    FineLedger charge =
        fineLedgerRepository
            .findWithUserById(ledgerId)
            .filter(l -> l.getGroup().getId().equals(groupId))
            .orElseThrow(() -> new BusinessException(ErrorCode.FINE_LEDGER_NOT_FOUND));
    FineLedger waive = FineLedger.waive(charge, Instant.now(clock));
    if (fineLedgerRepository.existsWaiveByChargeId(charge.getId())) {
      throw new BusinessException(ErrorCode.ALREADY_WAIVED);
    }
    if (fineLedgerRepository.balanceOf(groupId, charge.getUser().getId()) < charge.getAmount()) {
      throw new BusinessException(ErrorCode.WAIVE_EXCEEDS_BALANCE);
    }
    try {
      // 제약 위반을 여기서 잡으려고 커밋 전에 flush 한다.
      fineLedgerRepository.saveAndFlush(waive);
    } catch (DataIntegrityViolationException e) {
      if (violates(e, FineLedger.UNIQUE_WAIVE_PER_CHARGE)) {
        throw new BusinessException(ErrorCode.ALREADY_WAIVED);
      }
      throw e;
    }
    return FineLedgerItem.from(waive);
  }

  /**
   * 사용자에게서 받은 돈을 납부로 기록한다. 특정 CHARGE 에 묶지 않고 잔액에서 뺀다. 그룹을 나간 사용자도 잔액이 남아 있으면 된다.
   *
   * <p>금액이 그 사용자의 현재 잔액보다 크면 {@code PAYMENT_EXCEEDS_BALANCE}. (원장 기록이 없는 사용자는 잔액이 0이라 여기서
   * 거절된다)
   */
  @Transactional
  public FineLedgerItem recordPayment(Long userId, Long groupId, Long targetUserId, long amount) {
    GroupMember membership = validateOwnerLockingGroup(userId, groupId);
    if (fineLedgerRepository.balanceOf(groupId, targetUserId) < amount) {
      throw new BusinessException(ErrorCode.PAYMENT_EXCEEDS_BALANCE);
    }
    FineLedger payment =
        fineLedgerRepository.save(
            FineLedger.payment(
                membership.getGroup(),
                userService.getReference(targetUserId),
                amount,
                Instant.now(clock)));
    return FineLedgerItem.from(payment);
  }

  /**
   * 멤버·방장 검사를 한 뒤 그룹 행을 잠근다. 잠금은 이 트랜잭션이 끝날 때 풀린다.
   *
   * <p>권한 검사는 잠금 밖에서 한다. 방장 위임 같은 역할 변경 기능이 없고 방장은 그룹을 나갈 수 없다는 전제다. 역할 변경을 추가하면
   * 잠근 뒤 방장 여부를 다시 확인해야 한다. (그룹 삭제는 잠금 쿼리가 {@code deleted_at} 을 다시 보므로 괜찮다)
   */
  private GroupMember validateOwnerLockingGroup(Long userId, Long groupId) {
    GroupMember membership = groupMembershipReader.getMembership(userId, groupId);
    membership.validateOwner();
    groupMembershipReader.lockGroup(groupId);
    return membership;
  }

  /** 이 예외가 {@code constraintName} 제약 위반 때문인지 본다. */
  private static boolean violates(DataIntegrityViolationException e, String constraintName) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof ConstraintViolationException cve
          && constraintName.equalsIgnoreCase(cve.getConstraintName())) {
        return true;
      }
    }
    return false;
  }
}
