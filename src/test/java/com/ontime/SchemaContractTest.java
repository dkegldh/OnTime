package com.ontime;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.support.MutableClockConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Flyway 마이그레이션이 만든 스키마가 기준 파일({@value #EXPECTED_RESOURCE})과 같은지 본다.
 *
 * <p>{@code ddl-auto: validate} 는 테이블·컬럼·타입만 보고 제약·인덱스·기본값·길이는 보지 않는다. 그래서 이름 없이 만든 enum
 * CHECK, Hibernate 가 자동으로 이름 붙인 FK, {@code ON DELETE CASCADE}, 부분 인덱스의 {@code WHERE} 가 마이그레이션에서
 * 빠지거나 바뀌어도 다른 테스트는 통과한다. 이 테스트는 PostgreSQL 카탈로그에서 아래를 한 줄씩 뽑아 기준 파일과 줄 단위로
 * 비교한다. 빠진 줄과 더해진 줄을 모두 실패로 본다.
 *
 * <ul>
 *   <li>{@code schema}, {@code extension}: 시스템 스키마 밖의 스키마, 설치된 확장
 *   <li>{@code table}: 스키마·테이블, {@code UNLOGGED}, 행 수준 보안(RLS)
 *   <li>{@code column}: 테이블·컬럼, 타입(길이 포함), 기본값과 다른 정렬 규칙, NOT NULL, 기본값, identity
 *   <li>{@code constraint}: 테이블, 이름, 종류({@code pg_constraint.contype}), 정의({@code pg_get_constraintdef}). NOT
 *       NULL 은 {@code column} 줄에서 보고, {@code NOT VALID} 이거나 {@code NO INHERIT} 인 NOT NULL 만 여기서 본다
 *   <li>{@code index}: 이름, 정의({@code pg_indexes.indexdef}). 제약이 만든 인덱스 포함
 *   <li>{@code sequence}: identity 시퀀스를 포함한 모든 시퀀스의 타입·시작값·증가값·범위·캐시·순환
 *   <li>{@code view}, {@code trigger}, {@code function}, {@code type}: 뷰(정의 포함), 사용자 트리거(정의 포함), 함수(본문
 *       해시), ENUM·도메인·범위·독립 복합 타입. 지금 스키마에는 없고, 생기면 기준 파일에 드러난다 (PostgreSQL ENUM 타입은
 *       CLAUDE.md 가 금지)
 * </ul>
 *
 * <p>Flyway 기록 테이블({@code flyway_schema_history})은 Flyway 가 관리하므로 뺀다. 컬럼 순서와 권한(GRANT)은 보지 않는다.
 *
 * <p><b>새 마이그레이션을 추가하면 기준 파일도 함께 고친다.</b> 테스트는 실행할 때마다 실제 스키마를 {@value #ACTUAL_OUTPUT} 에
 * 쓴다. 바뀐 내용이 마이그레이션의 의도와 같은지 확인한 뒤 그 파일의 내용으로 기준 파일의 본문을 바꾼다. 스키마 변경이 PR
 * diff 에 기준 파일의 줄 변화로 드러난다.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, MutableClockConfig.class})
class SchemaContractTest {

  static final String EXPECTED_RESOURCE = "schema/expected-schema.txt";
  static final String ACTUAL_OUTPUT = "build/schema-contract/actual-schema.txt";

  /** {@code n} 은 {@code pg_namespace} 별칭. PostgreSQL 이 관리하는 스키마를 뺀다. */
  private static final String USER_SCHEMA =
      " n.nspname not in ('pg_catalog', 'information_schema') and n.nspname not like 'pg\\_%'";

  private static final String SCHEMAS_SQL =
      "select format('schema %s', n.nspname) from pg_namespace n where" + USER_SCHEMA;

  private static final String EXTENSIONS_SQL =
      "select format('extension %s', extname) from pg_extension";

  private static final String TABLES_SQL =
      "select format('table %s.%s%s%s%s',"
          + " n.nspname, c.relname,"
          + " case c.relkind when 'p' then ' partitioned' else '' end,"
          + " case c.relpersistence when 'u' then ' unlogged' else '' end,"
          + " case when c.relrowsecurity then ' row level security' else '' end"
          + " || case when c.relforcerowsecurity then ' forced' else '' end)"
          + " from pg_class c"
          + " join pg_namespace n on n.oid = c.relnamespace"
          + " where"
          + USER_SCHEMA
          + " and c.relkind in ('r', 'p') and c.relname <> 'flyway_schema_history'";

  private static final String COLUMNS_SQL =
      "select format('column %s.%s %s%s%s%s%s',"
          + " c.relname, a.attname, format_type(a.atttypid, a.atttypmod),"
          + " case when a.attcollation <> t.typcollation"
          + " then ' collate ' || quote_ident(co.collname) else '' end,"
          + " case when a.attnotnull then ' not null' else '' end,"
          + " coalesce(' default ' || pg_get_expr(d.adbin, d.adrelid), ''),"
          + " case a.attidentity when 'd' then ' identity by default'"
          + " when 'a' then ' identity always' else '' end)"
          + " from pg_attribute a"
          + " join pg_class c on c.oid = a.attrelid"
          + " join pg_namespace n on n.oid = c.relnamespace"
          + " join pg_type t on t.oid = a.atttypid"
          + " left join pg_collation co on co.oid = a.attcollation"
          + " left join pg_attrdef d on d.adrelid = a.attrelid and d.adnum = a.attnum"
          + " where n.nspname = 'public' and c.relkind in ('r', 'p')"
          + " and c.relname <> 'flyway_schema_history'"
          + " and a.attnum > 0 and not a.attisdropped";

  private static final String CONSTRAINTS_SQL =
      "select format('constraint %s.%s %s %s',"
          + " c.relname, con.conname, con.contype, pg_get_constraintdef(con.oid))"
          + " from pg_constraint con"
          + " join pg_class c on c.oid = con.conrelid"
          + " join pg_namespace n on n.oid = c.relnamespace"
          + " where n.nspname = 'public' and c.relname <> 'flyway_schema_history'"
          // PostgreSQL 18 은 NOT NULL 도 contype 'n' 으로 기록한다. 보통의 NOT NULL 은 column 줄이 보므로 빼고,
          // attnotnull 만으로는 구별되지 않는 NOT VALID(기존 NULL 행이 남을 수 있음)와 NO INHERIT 만 남긴다.
          + " and (con.contype <> 'n' or not con.convalidated or con.connoinherit)";

  private static final String INDEXES_SQL =
      "select format('index %s %s', indexname, indexdef)"
          + " from pg_indexes"
          + " where schemaname = 'public' and tablename <> 'flyway_schema_history'";

  private static final String SEQUENCES_SQL =
      "select format('sequence %s.%s %s start %s increment %s min %s max %s cache %s%s',"
          + " schemaname, sequencename, data_type, start_value, increment_by,"
          + " min_value, max_value, cache_size, case when cycle then ' cycle' else '' end)"
          + " from pg_sequences"
          + " where schemaname not in ('pg_catalog', 'information_schema')";

  private static final String VIEWS_SQL =
      "select format('view %s.%s %s %s', n.nspname, c.relname, c.relkind, pg_get_viewdef(c.oid))"
          + " from pg_class c"
          + " join pg_namespace n on n.oid = c.relnamespace"
          + " where"
          + USER_SCHEMA
          + " and c.relkind in ('v', 'm')";

  private static final String TRIGGERS_SQL =
      "select format('trigger %s.%s %s', c.relname, tg.tgname, pg_get_triggerdef(tg.oid))"
          + " from pg_trigger tg"
          + " join pg_class c on c.oid = tg.tgrelid"
          + " join pg_namespace n on n.oid = c.relnamespace"
          + " where"
          + USER_SCHEMA
          + " and not tg.tgisinternal";

  private static final String FUNCTIONS_SQL =
      "select format('function %s %s %s', p.oid::regprocedure, p.prokind, md5(coalesce(p.prosrc, '')))"
          + " from pg_proc p"
          + " join pg_namespace n on n.oid = p.pronamespace"
          + " where"
          + USER_SCHEMA;

  private static final String TYPES_SQL =
      "select format('type %s.%s %s', n.nspname, t.typname, t.typtype)"
          + " from pg_type t"
          + " join pg_namespace n on n.oid = t.typnamespace"
          + " left join pg_class c on c.oid = t.typrelid"
          + " where"
          + USER_SCHEMA
          + " and (t.typtype in ('e', 'd', 'r', 'm') or (t.typtype = 'c' and c.relkind = 'c'))";

  private static final List<String> SCHEMA_QUERIES =
      List.of(
          SCHEMAS_SQL,
          EXTENSIONS_SQL,
          TABLES_SQL,
          COLUMNS_SQL,
          CONSTRAINTS_SQL,
          INDEXES_SQL,
          SEQUENCES_SQL,
          VIEWS_SQL,
          TRIGGERS_SQL,
          FUNCTIONS_SQL,
          TYPES_SQL);

  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("마이그레이션이 만든 컬럼·제약·인덱스가 기준 파일과 줄 단위로 같다")
  void migratedSchema_matchesExpectedSchemaFile() throws IOException {
    // given
    List<String> expected = readExpected();

    // when
    List<String> actual = readActualSchema();
    writeActual(actual);

    // then
    List<String> missing = minus(expected, actual);
    List<String> unexpected = minus(actual, expected);
    assertThat(missing.isEmpty() && unexpected.isEmpty())
        .as(
            "스키마가 기준 파일(src/test/resources/%s)과 다릅니다.%n"
                + "기준 파일에만 있음 (마이그레이션에서 빠짐) %d줄:%n%s%n"
                + "실제 스키마에만 있음 (기준 파일에 없음) %d줄:%n%s%n"
                + "새 마이그레이션 때문이라면 %s 의 내용으로 기준 파일 본문을 바꾸세요.",
            EXPECTED_RESOURCE,
            missing.size(),
            indent(missing),
            unexpected.size(),
            indent(unexpected),
            ACTUAL_OUTPUT)
        .isTrue();
  }

  @Test
  @DisplayName("기준 파일은 비어 있지 않고 정렬돼 있으며 중복 줄이 없다")
  void expectedSchemaFile_isSortedWithoutDuplicates() throws IOException {
    // when
    List<String> expected = readExpected();

    // then
    assertThat(expected).isNotEmpty().isSorted().doesNotHaveDuplicates();
  }

  /** 실제 스키마를 줄 목록으로 뽑는다. DB 정렬 규칙(collation)에 흔들리지 않도록 Java 에서 정렬한다. */
  private List<String> readActualSchema() {
    List<String> lines = new ArrayList<>();
    for (String sql : SCHEMA_QUERIES) {
      lines.addAll(jdbcTemplate.queryForList(sql, String.class));
    }
    lines.sort(null);
    return lines;
  }

  /** 기준 파일을 읽는다. 빈 줄과 {@code #} 로 시작하는 설명 줄은 뺀다. */
  private static List<String> readExpected() throws IOException {
    try (InputStream in = new ClassPathResource(EXPECTED_RESOURCE).getInputStream()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .lines()
          .filter(line -> !line.isBlank() && !line.startsWith("#"))
          .collect(Collectors.toList());
    }
  }

  private static void writeActual(List<String> actual) throws IOException {
    Path out = Path.of(ACTUAL_OUTPUT);
    Files.createDirectories(out.getParent());
    Files.write(out, actual, StandardCharsets.UTF_8);
  }

  /** 줄 수까지 센 차집합. {@code from} 에 {@code remove} 보다 많이 나오는 만큼 그 줄을 남긴다. */
  private static List<String> minus(List<String> from, List<String> remove) {
    Map<String, Integer> remaining = new HashMap<>();
    remove.forEach(line -> remaining.merge(line, 1, Integer::sum));
    List<String> result = new ArrayList<>();
    for (String line : from) {
      if (remaining.getOrDefault(line, 0) > 0) {
        remaining.merge(line, -1, Integer::sum);
      } else {
        result.add(line);
      }
    }
    return result;
  }

  private static String indent(List<String> lines) {
    return lines.stream().map(line -> "  " + line).collect(Collectors.joining(System.lineSeparator()));
  }
}
