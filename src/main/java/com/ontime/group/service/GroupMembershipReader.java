package com.ontime.group.service;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.group.domain.GroupMember;
import com.ontime.group.repository.GroupMemberRepository;
import com.ontime.group.repository.MeetingGroupRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 그룹 서비스들이 같이 쓰는 "삭제되지 않은 그룹의 멤버인가" 검사. 호출하는 서비스의 트랜잭션 안에서 쓴다. */
@Component
@RequiredArgsConstructor
public class GroupMembershipReader {

  private final MeetingGroupRepository meetingGroupRepository;
  private final GroupMemberRepository groupMemberRepository;

  /**
   * 삭제되지 않은 그룹에서 사용자의 멤버 정보를 찾는다.
   *
   * <p>그룹이 없거나 삭제됐으면 {@code GROUP_NOT_FOUND}, 멤버가 아니면 {@code NOT_GROUP_MEMBER}.
   */
  public GroupMember getMembership(Long userId, Long groupId) {
    meetingGroupRepository
        .findByIdAndDeletedAtIsNull(groupId)
        .orElseThrow(() -> new BusinessException(ErrorCode.GROUP_NOT_FOUND));
    return groupMemberRepository
        .findByGroupIdAndUserId(groupId, userId)
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_GROUP_MEMBER));
  }

  /**
   * 삭제되지 않은 그룹 행을 잠근다(PostgreSQL {@code SELECT ... FOR NO KEY UPDATE}). 잠금은 호출한 서비스의 트랜잭션이 끝날 때
   * 풀린다. 같은 그룹의 벌금 면제·납부를 하나씩 진행할 때 쓴다. 그룹을 참조하는 INSERT(FK 검사의 {@code FOR KEY SHARE})와는
   * 충돌하지 않는다.
   *
   * <p>권한 검사를 마친 뒤 부른다. 거절될 요청이 잠금을 잡아 정상 요청을 기다리게 하지 않기 위해서다. 그 사이 그룹이 삭제됐으면
   * {@code GROUP_NOT_FOUND}.
   */
  public void lockGroup(Long groupId) {
    meetingGroupRepository
        .findByIdForUpdate(groupId)
        .orElseThrow(() -> new BusinessException(ErrorCode.GROUP_NOT_FOUND));
  }
}
