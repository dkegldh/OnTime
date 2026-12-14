-- fine_ledger 그룹 단위 조회 인덱스 (#86). 측정 방법과 전후 실행 계획은 docs/perf/fine-ledger-index.md 참고.
--
-- 벌금 요약, 원장 내역(id 내림차순 커서), 잔액 검사가 모두 group_id 로 거르는데 인덱스가 없어,
-- 원장 53만 행에서 매번 테이블 전체를 읽었다(그룹 원장 약 270행을 얻으려고 약 53만 행을 거름).
-- 원장 내역 첫 페이지는 PK 역순 스캔을 쓰는데, 일찍 활동이 끝난 그룹이면 테이블 대부분을 거슬러 읽었다.

-- 그룹 원장을 id 순서로: 원장 내역 페이지(order by id desc, id < cursor), 요약 집계, 잔액 검사(user_id 는 그룹 행 안에서 거름)
create index idx_fine_ledger_group_id
    on fine_ledger (group_id, id);

-- 그룹의 WAIVE 만: 요약에서 CHARGE 가 면제됐는지 볼 때 그 그룹의 WAIVE 만 읽는다.
-- 기존 uk_fine_ledger_waive_ref(ref_ledger_id, WAIVE 부분)로는 전체 WAIVE 를 처음부터 읽었다.
create index idx_fine_ledger_waive_group_ref
    on fine_ledger (group_id, ref_ledger_id)
    where type = 'WAIVE';
