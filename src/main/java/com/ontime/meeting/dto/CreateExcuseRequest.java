package com.ontime.meeting.dto;

import com.ontime.meeting.domain.ExcuseRequest;
import jakarta.validation.constraints.Size;

/** 빠지기 신청 요청. 사유는 선택이고 보낸 값 그대로(앞뒤 공백 포함) 최대 100자다. 앞뒤 공백을 지운 뒤 비었으면 저장하지 않는다. */
public record CreateExcuseRequest(@Size(max = ExcuseRequest.REASON_MAX_LENGTH) String reason) {}
