package com.ontime.global.idempotency;

/**
 * Redis 에 저장하는 한 키의 상태. {@code status} 가 없으면 처리 중이고, 있으면 성공한 응답이 저장된 것이다.
 *
 * @param owner 처리 중 표시를 건 요청을 가리키는 무작위 값. 결과 저장과 삭제는 아직 이 요청의 표시일 때만 한다.
 * @param requestHash 메서드·경로·쿼리·본문의 SHA-256. 같은 키로 다른 요청을 보냈는지 가린다.
 */
record IdempotencyRecord(
    String owner,
    String requestHash,
    Integer status,
    String contentType,
    String location,
    String body) {

  static IdempotencyRecord inProgress(String owner, String requestHash) {
    return new IdempotencyRecord(owner, requestHash, null, null, null, null);
  }

  IdempotencyRecord completed(int status, String contentType, String location, String body) {
    return new IdempotencyRecord(owner, requestHash, status, contentType, location, body);
  }

  boolean isCompleted() {
    return status != null;
  }
}
