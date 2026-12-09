package com.ontime.support;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 통합 테스트 정리용. public 스키마의 모든 테이블을 한 번에 {@code TRUNCATE ... CASCADE} 로 비운다.
 *
 * <p>벌금 원장({@code fine_ledger})은 append-only 라 운영 코드에 삭제 경로가 없다. 원장 행을 만드는 테스트는 repository 로
 * 원장을 지우는 대신 이 클래스로 전체 테이블을 비운다. (테스트 전용, 운영 코드에서 쓰지 않음)
 *
 * <p>Flyway 기록 테이블({@code flyway_schema_history})은 비우지 않는다. 비우면 같은 DB로 컨텍스트를 다시 띄울 때 Flyway 가
 * 적용된 마이그레이션을 다시 실행하려다 실패한다.
 *
 * <p>ShedLock 잠금 테이블({@code shedlock})도 비우지 않는다. ShedLock 은 한 번 만든 잠금 행을 메모리에 기억하고 그 뒤로는
 * UPDATE 만 하므로, 행이 지워지면 같은 컨텍스트에서는 잠금을 다시 얻지 못해(기억이 GC 로 사라지기 전까지) 스케줄러가 조용히
 * 건너뛰기만 한다. 잠금을 풀어야
 * 하는 테스트는 {@code lock_until} 을 과거로 바꾼다.
 */
public final class DatabaseCleaner {

  private DatabaseCleaner() {}

  public static void truncateAll(JdbcTemplate jdbcTemplate) {
    List<String> tables =
        jdbcTemplate.queryForList(
            "select quote_ident(tablename) from pg_tables"
                + " where schemaname = 'public'"
                + " and tablename not in ('flyway_schema_history', 'shedlock')",
            String.class);
    if (!tables.isEmpty()) {
      jdbcTemplate.execute("truncate table " + String.join(", ", tables) + " cascade");
    }
  }
}
