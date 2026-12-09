package com.ontime;

import static org.assertj.core.api.Assertions.assertThat;

import com.ontime.support.MutableClockConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
 * <p>{@code ddl-auto: validate} 는 테이블·컬럼·타입만 보고 제약·인덱스·기본값은 보지 않는다. 그래서 이름 없이 만든 enum
 * CHECK, Hibernate 가 자동으로 이름 붙인 FK, {@code ON DELETE CASCADE}, 부분 인덱스의 {@code WHERE} 가 마이그레이션에서
 * 빠지거나 바뀌어도 다른 테스트는 통과한다. 이 테스트는 PostgreSQL 카탈로그에서 아래를 한 줄씩 뽑아 기준 파일과 줄 단위로
 * 비교한다. 빠진 줄과 더해진 줄을 모두 실패로 본다.
 *
 * <ul>
 *   <li>{@code column}: 테이블·컬럼, 타입(길이 포함), NOT NULL, 기본값, identity
 *   <li>{@code constraint}: 테이블, 이름, 종류({@code pg_constraint.contype}), 정의({@code pg_get_constraintdef}).
 *       NOT NULL 은 {@code column} 줄에서 본다
 *   <li>{@code index}: 이름, 정의({@code pg_indexes.indexdef}). 제약이 만든 인덱스 포함
 * </ul>
 *
 * <p>Flyway 기록 테이블({@code flyway_schema_history})은 Flyway 가 관리하므로 뺀다.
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

  private static final String COLUMNS_SQL =
      "select format('column %s.%s %s%s%s%s',"
          + " c.relname, a.attname, format_type(a.atttypid, a.atttypmod),"
          + " case when a.attnotnull then ' not null' else '' end,"
          + " coalesce(' default ' || pg_get_expr(d.adbin, d.adrelid), ''),"
          + " case a.attidentity when 'd' then ' identity by default'"
          + " when 'a' then ' identity always' else '' end)"
          + " from pg_attribute a"
          + " join pg_class c on c.oid = a.attrelid"
          + " join pg_namespace n on n.oid = c.relnamespace"
          + " left join pg_attrdef d on d.adrelid = a.attrelid and d.adnum = a.attnum"
          + " where n.nspname = 'public' and c.relkind = 'r'"
          + " and c.relname <> 'flyway_schema_history'"
          + " and a.attnum > 0 and not a.attisdropped";

  private static final String CONSTRAINTS_SQL =
      "select format('constraint %s.%s %s %s',"
          + " c.relname, con.conname, con.contype, pg_get_constraintdef(con.oid))"
          + " from pg_constraint con"
          + " join pg_class c on c.oid = con.conrelid"
          + " join pg_namespace n on n.oid = c.relnamespace"
          + " where n.nspname = 'public' and c.relname <> 'flyway_schema_history'"
          // PostgreSQL 18 은 NOT NULL 도 contype 'n' 으로 기록한다. column 줄이 이미 보므로 뺀다.
          + " and con.contype <> 'n'";

  private static final String INDEXES_SQL =
      "select format('index %s %s', indexname, indexdef)"
          + " from pg_indexes"
          + " where schemaname = 'public' and tablename <> 'flyway_schema_history'";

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
    lines.addAll(jdbcTemplate.queryForList(COLUMNS_SQL, String.class));
    lines.addAll(jdbcTemplate.queryForList(CONSTRAINTS_SQL, String.class));
    lines.addAll(jdbcTemplate.queryForList(INDEXES_SQL, String.class));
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

  private static List<String> minus(List<String> from, List<String> remove) {
    return from.stream().filter(line -> !remove.contains(line)).collect(Collectors.toList());
  }

  private static String indent(List<String> lines) {
    return lines.stream().map(line -> "  " + line).collect(Collectors.joining(System.lineSeparator()));
  }
}
