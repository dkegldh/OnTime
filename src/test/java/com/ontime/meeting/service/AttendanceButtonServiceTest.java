package com.ontime.meeting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.ontime.global.error.BusinessException;
import com.ontime.global.error.ErrorCode;
import com.ontime.meeting.domain.AttendanceStatus;
import com.ontime.meeting.dto.ArriveRequest;
import com.ontime.meeting.dto.AttendanceResponse;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 출발/도착 재시도 계층: 무엇을 몇 번 다시 실행하는지. 실제 충돌과 응답은 {@code AttendanceButtonConflictTest} 가 본다.
 */
@ExtendWith(MockitoExtension.class)
class AttendanceButtonServiceTest {

  private static final Long USER_ID = 1L;
  private static final Long MEETING_ID = 10L;
  private static final ArriveRequest REQUEST = new ArriveRequest(37.4979, 127.0276);
  private static final AttendanceResponse LATE_ARRIVED =
      new AttendanceResponse(
          USER_ID,
          "방장",
          null,
          AttendanceStatus.LATE_ARRIVED,
          null,
          Instant.parse("2026-12-31T10:10:00Z"));

  @Mock private MeetingService meetingService;
  @InjectMocks private AttendanceButtonService attendanceButtonService;

  private static ObjectOptimisticLockingFailureException conflict() {
    return new ObjectOptimisticLockingFailureException("Attendance", 1L);
  }

  @Test
  @DisplayName("도착이 한 번 충돌하면 한 번 다시 실행해 그 결과를 돌려준다")
  void arrive_conflictOnce_retriesOnceAndReturnsSecondResult() {
    // given
    given(meetingService.arrive(USER_ID, MEETING_ID, REQUEST))
        .willThrow(conflict())
        .willReturn(LATE_ARRIVED);

    // when
    AttendanceResponse response = attendanceButtonService.arrive(USER_ID, MEETING_ID, REQUEST);

    // then
    assertThat(response).isEqualTo(LATE_ARRIVED);
    verify(meetingService, times(2)).arrive(USER_ID, MEETING_ID, REQUEST);
  }

  @Test
  @DisplayName("다시 실행도 충돌하면 더 실행하지 않고 그 충돌을 그대로 던진다 (응답은 409 CONCURRENT_UPDATE)")
  void depart_conflictTwice_rethrowsAfterTwoCalls() {
    // given
    ObjectOptimisticLockingFailureException second = conflict();
    given(meetingService.depart(USER_ID, MEETING_ID)).willThrow(conflict()).willThrow(second);

    // when & then
    assertThatThrownBy(() -> attendanceButtonService.depart(USER_ID, MEETING_ID)).isSameAs(second);
    verify(meetingService, times(2)).depart(USER_ID, MEETING_ID);
  }

  @Test
  @DisplayName("규칙 위반(BusinessException)은 다시 실행하지 않고 같은 ErrorCode로 그대로 던진다")
  void depart_businessException_notRetried() {
    // given
    given(meetingService.depart(USER_ID, MEETING_ID))
        .willThrow(new BusinessException(ErrorCode.MEETING_NOT_OPEN));

    // when & then: 다시 실행하면 그사이 버튼 오픈 시각을 넘겨 결과가 바뀔 수 있다
    assertThatThrownBy(() -> attendanceButtonService.depart(USER_ID, MEETING_ID))
        .isInstanceOf(BusinessException.class)
        .extracting("errorCode")
        .isEqualTo(ErrorCode.MEETING_NOT_OPEN);
    verify(meetingService, times(1)).depart(USER_ID, MEETING_ID);
  }

  @Test
  @DisplayName("낙관적 락 충돌이 아닌 DB 예외는 다시 실행하지 않고 그대로 던진다")
  void arrive_otherDataAccessException_notRetried() {
    // given
    DataIntegrityViolationException failure = new DataIntegrityViolationException("FK 위반");
    given(meetingService.arrive(USER_ID, MEETING_ID, REQUEST)).willThrow(failure);

    // when & then
    assertThatThrownBy(() -> attendanceButtonService.arrive(USER_ID, MEETING_ID, REQUEST))
        .isSameAs(failure);
    verify(meetingService, times(1)).arrive(USER_ID, MEETING_ID, REQUEST);
  }

  @Test
  @DisplayName("트랜잭션 안에서 부르면 실행하지 않고 바로 실패한다 (재시도가 충돌한 트랜잭션 안에서 돌기 때문)")
  void arrive_insideTransaction_failsWithoutCalling() {
    // given
    TransactionSynchronizationManager.setActualTransactionActive(true);
    try {
      // when & then
      assertThatThrownBy(() -> attendanceButtonService.arrive(USER_ID, MEETING_ID, REQUEST))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("트랜잭션 밖에서");
      verify(meetingService, never()).arrive(USER_ID, MEETING_ID, REQUEST);
    } finally {
      TransactionSynchronizationManager.setActualTransactionActive(false);
    }
  }
}
