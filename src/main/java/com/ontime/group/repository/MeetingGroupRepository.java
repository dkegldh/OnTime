package com.ontime.group.repository;

import com.ontime.group.domain.MeetingGroup;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MeetingGroupRepository extends JpaRepository<MeetingGroup, Long> {

  /** 삭제(soft delete)되지 않은 그룹만 찾는다. */
  Optional<MeetingGroup> findByIdAndDeletedAtIsNull(Long id);

  /**
   * 삭제되지 않은 그룹을 {@code SELECT ... FOR UPDATE} 로 읽는다. 같은 그룹의 벌금 잔액 검사와 면제·납부 기록을 하나씩 진행하게
   * 한다. (원장은 append-only 라 행 버전으로 막을 수 없다)
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select g from MeetingGroup g where g.id = :id and g.deletedAt is null")
  Optional<MeetingGroup> findByIdForUpdate(@Param("id") Long id);
}
