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
 */
public final class DatabaseCleaner {

  private DatabaseCleaner() {}

  public static void truncateAll(JdbcTemplate jdbcTemplate) {
    List<String> tables =
        jdbcTemplate.queryForList(
            "select quote_ident(tablename) from pg_tables"
                + " where schemaname = 'public' and tablename <> 'flyway_schema_history'",
            String.class);
    if (!tables.isEmpty()) {
      jdbcTemplate.execute("truncate table " + String.join(", ", tables) + " cascade");
    }
  }
}
