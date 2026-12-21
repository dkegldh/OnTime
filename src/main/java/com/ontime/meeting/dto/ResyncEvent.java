package com.ontime.meeting.dto;

/**
 * 실시간 이벤트 {@code resync}: 참석 상태 말고 다른 것(그룹 규칙·멤버·삭제)이 바뀌어 상세를 다시 받아야 함. 보낸 뒤 서버가 스트림을
 * 닫고, 프론트는 새 연결 토큰으로 다시 연결해 새 {@code snapshot} 을 받는다.
 */
public record ResyncEvent(Long meetingId) {}
