package io.github.datagenplorix.commonbase.governance.collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Pure SQL/type mapping tests for the collection copy job. The PostgreSQL and
 * MySQL SQL shapes are covered without a database; real PostgreSQL execution
 * is covered by {@link CollectionExecutionIntegrationTest}. MySQL execution
 * itself is not available in the isolated compose environment, so the MySQL
 * dialect mapping/quoting is pinned here.
 */
class CollectionSqlSupportTest {

    private static final String PG = CollectionSqlSupport.POSTGRESQL;
    private static final String MYSQL = CollectionSqlSupport.MYSQL;

    @Test
    void quotesAndBuildsSelectInsertDeleteSqlPerDialect() {
        assertThat(CollectionSqlSupport.quote(PG, "a\"b")).isEqualTo("\"a\"\"b\"");
        assertThat(CollectionSqlSupport.quote(MYSQL, "a`b")).isEqualTo("`a``b`");
        assertThat(CollectionSqlSupport.qualifiedTable(PG, "s", "t")).isEqualTo("\"s\".\"t\"");
        assertThat(CollectionSqlSupport.qualifiedTable(MYSQL, "s", "t")).isEqualTo("`s`.`t`");

        assertThat(CollectionSqlSupport.selectSql(PG, "s", "t", List.of("id", "order_no")))
                .isEqualTo("SELECT \"id\", \"order_no\" FROM \"s\".\"t\"");
        assertThat(CollectionSqlSupport.selectSql(MYSQL, "s", "t", List.of("id", "order_no")))
                .isEqualTo("SELECT `id`, `order_no` FROM `s`.`t`");

        assertThat(CollectionSqlSupport.insertSql(PG, "s", "t", List.of("id", "order_no")))
                .isEqualTo("INSERT INTO \"s\".\"t\" (\"id\", \"order_no\") VALUES (?, ?)");
        assertThat(CollectionSqlSupport.insertSql(MYSQL, "s", "t", List.of("id", "order_no")))
                .isEqualTo("INSERT INTO `s`.`t` (`id`, `order_no`) VALUES (?, ?)");

        assertThat(CollectionSqlSupport.deleteAllSql(PG, "s", "t"))
                .isEqualTo("DELETE FROM \"s\".\"t\"");
        assertThat(CollectionSqlSupport.deleteAllSql(MYSQL, "s", "t"))
                .isEqualTo("DELETE FROM `s`.`t`");
    }

    @Test
    void postgresCreateTableStatementsCarryTableAndColumnComments() {
        List<String> statements = CollectionSqlSupport.createTableStatements(
                PG,
                "s",
                "orders",
                List.of(
                        new CollectionSqlSupport.ColumnSpec("id", "BIGINT", "订单主键"),
                        new CollectionSqlSupport.ColumnSpec("order_no", "VARCHAR(64)", "order's number"),
                        new CollectionSqlSupport.ColumnSpec("created_at", "TIMESTAMP WITH TIME ZONE", "创建时间")),
                "订单表");
        assertThat(statements).hasSize(5);
        assertThat(statements.get(0)).isEqualTo(
                "CREATE TABLE \"s\".\"orders\" (\"id\" BIGINT, \"order_no\" VARCHAR(64),"
                        + " \"created_at\" TIMESTAMP WITH TIME ZONE)");
        assertThat(statements.get(1)).isEqualTo("COMMENT ON TABLE \"s\".\"orders\" IS '订单表'");
        assertThat(statements.get(2)).isEqualTo("COMMENT ON COLUMN \"s\".\"orders\".\"id\" IS '订单主键'");
        assertThat(statements.get(3))
                .isEqualTo("COMMENT ON COLUMN \"s\".\"orders\".\"order_no\" IS 'order''s number'");
        assertThat(statements.get(4))
                .isEqualTo("COMMENT ON COLUMN \"s\".\"orders\".\"created_at\" IS '创建时间'");
    }

    @Test
    void mysqlCreateTableStatementUsesInlineComments() {
        List<String> statements = CollectionSqlSupport.createTableStatements(
                MYSQL,
                "s",
                "orders",
                List.of(
                        new CollectionSqlSupport.ColumnSpec("id", "INTEGER", "订单主键"),
                        new CollectionSqlSupport.ColumnSpec("name", "VARCHAR(64)", "名称"),
                        new CollectionSqlSupport.ColumnSpec("amount", "NUMERIC(12,2)", "金额")),
                "订单's 表");
        assertThat(statements).hasSize(1);
        assertThat(statements.get(0)).isEqualTo(
                "CREATE TABLE `s`.`orders` (`id` INT COMMENT '订单主键',"
                        + " `name` VARCHAR(64) COMMENT '名称',"
                        + " `amount` DECIMAL(12,2) COMMENT '金额')"
                        + " ENGINE=InnoDB COMMENT='订单''s 表'");
    }

    @Test
    void blankCommentsFallBackToNonBlankDefaults() {
        List<String> statements = CollectionSqlSupport.createTableStatements(
                PG,
                "s",
                "t",
                List.of(new CollectionSqlSupport.ColumnSpec("c", "TEXT", "  ")),
                null);
        assertThat(statements.get(1)).isEqualTo("COMMENT ON TABLE \"s\".\"t\" IS 'collection table t'");
        assertThat(statements.get(2)).isEqualTo("COMMENT ON COLUMN \"s\".\"t\".\"c\" IS 'column c'");
    }

    @Test
    void mapsCanonicalTypesBetweenPostgresqlAndMysql() {
        // PostgreSQL target: MySQL source types and PG canonical types.
        assertThat(CollectionSqlSupport.mapType(PG, "INT")).isEqualTo("INTEGER");
        assertThat(CollectionSqlSupport.mapType(PG, "INTEGER")).isEqualTo("INTEGER");
        assertThat(CollectionSqlSupport.mapType(PG, "BIGINT")).isEqualTo("BIGINT");
        assertThat(CollectionSqlSupport.mapType(PG, "TINYINT")).isEqualTo("SMALLINT");
        assertThat(CollectionSqlSupport.mapType(PG, "DATETIME")).isEqualTo("TIMESTAMP");
        assertThat(CollectionSqlSupport.mapType(PG, "DECIMAL(12,2)")).isEqualTo("NUMERIC(12,2)");
        assertThat(CollectionSqlSupport.mapType(PG, "VARCHAR(64)")).isEqualTo("VARCHAR(64)");
        assertThat(CollectionSqlSupport.mapType(PG, "TEXT")).isEqualTo("TEXT");
        assertThat(CollectionSqlSupport.mapType(PG, "BOOLEAN")).isEqualTo("BOOLEAN");
        assertThat(CollectionSqlSupport.mapType(PG, "TIMESTAMP WITH TIME ZONE"))
                .isEqualTo("TIMESTAMP WITH TIME ZONE");
        assertThat(CollectionSqlSupport.mapType(PG, "JSONB")).isEqualTo("JSONB");
        assertThat(CollectionSqlSupport.mapType(PG, "YEAR")).isEqualTo("SMALLINT");
        assertThat(CollectionSqlSupport.mapType(PG, "LONGTEXT")).isEqualTo("TEXT");
        assertThat(CollectionSqlSupport.mapType(PG, "LONGBLOB")).isEqualTo("BYTEA");

        // MySQL target: PostgreSQL canonical types.
        assertThat(CollectionSqlSupport.mapType(MYSQL, "INTEGER")).isEqualTo("INT");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "BIGINT")).isEqualTo("BIGINT");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "SMALLINT")).isEqualTo("SMALLINT");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "BOOLEAN")).isEqualTo("TINYINT(1)");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "REAL")).isEqualTo("FLOAT");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "DOUBLE PRECISION")).isEqualTo("DOUBLE");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "NUMERIC(12,2)")).isEqualTo("DECIMAL(12,2)");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "VARCHAR(64)")).isEqualTo("VARCHAR(64)");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "TIMESTAMP")).isEqualTo("DATETIME");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "UUID")).isEqualTo("VARCHAR(36)");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "BYTEA")).isEqualTo("LONGBLOB");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "JSONB")).isEqualTo("JSON");
        // PostgreSQL TEXT is unbounded; MySQL TEXT is only 64 KiB. The shared
        // canonical TEXT maps to LONGTEXT for MySQL targets; existing TEXT
        // target tables stay compatible (checked below).
        assertThat(CollectionSqlSupport.mapType(MYSQL, "TEXT")).isEqualTo("LONGTEXT");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "MEDIUMTEXT")).isEqualTo("MEDIUMTEXT");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "LONGTEXT")).isEqualTo("LONGTEXT");

        // Time-zone-aware types are refused for MySQL instead of silently losing
        // the offset in DATETIME/TIME.
        assertThatThrownBy(() -> CollectionSqlSupport.mapType(MYSQL, "TIMESTAMP WITH TIME ZONE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("time zone")
                .hasMessageContaining("MySQL target");
        assertThatThrownBy(() -> CollectionSqlSupport.mapType(MYSQL, "TIMESTAMPTZ"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("time zone");
        assertThatThrownBy(() -> CollectionSqlSupport.mapType(MYSQL, "TIME WITH TIME ZONE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("time zone");

        // BIT(n): a single bit may become BOOLEAN on PostgreSQL; wider bit fields
        // keep their width on MySQL and are refused for PostgreSQL targets.
        assertThat(CollectionSqlSupport.mapType(PG, "BIT")).isEqualTo("BOOLEAN");
        assertThat(CollectionSqlSupport.mapType(PG, "BIT(1)")).isEqualTo("BOOLEAN");
        assertThatThrownBy(() -> CollectionSqlSupport.mapType(PG, "BIT(8)"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BIT(8)")
                .hasMessageContaining("bit width");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "BIT")).isEqualTo("BIT(1)");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "BIT(1)")).isEqualTo("BIT(1)");
        assertThat(CollectionSqlSupport.mapType(MYSQL, "BIT(8)")).isEqualTo("BIT(8)");

        // Unsigned MySQL integers remain unsupported but fail with a clear hint.
        assertThatThrownBy(() -> CollectionSqlSupport.mapType(PG, "INT UNSIGNED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsigned integer type is not supported")
                .hasMessageContaining("INT UNSIGNED");
        assertThatThrownBy(() -> CollectionSqlSupport.mapType(PG, "BIGINT UNSIGNED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsigned");
        assertThatThrownBy(() -> CollectionSqlSupport.mapType(MYSQL, "BIGINT UNSIGNED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsigned");

        assertThatThrownBy(() -> CollectionSqlSupport.mapType(PG, "GEOMETRY"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported column type");
        assertThatThrownBy(() -> CollectionSqlSupport.mapType(MYSQL, "GEOMETRY"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported column type");
        assertThatThrownBy(() -> CollectionSqlSupport.mapType("HIVE", "STRING"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksExistingTargetColumnTypesWithoutSilentTruncation() {
        assertThat(CollectionSqlSupport.typeCompatible("VARCHAR(64)", "VARCHAR(64)")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("VARCHAR(64)", "VARCHAR(128)")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("VARCHAR(64)", "VARCHAR(32)")).isFalse();
        assertThat(CollectionSqlSupport.typeCompatible("VARCHAR(64)", "TEXT")).isFalse();
        assertThat(CollectionSqlSupport.typeCompatible("CHAR(4)", "CHAR(8)")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("BIGINT", "BIGINT")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("BIGINT", "INTEGER")).isFalse();
        assertThat(CollectionSqlSupport.typeCompatible("NUMERIC(12,2)", "NUMERIC(12,2)")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("NUMERIC(12,2)", "NUMERIC(14,2)")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("NUMERIC(12,2)", "NUMERIC(10,2)")).isFalse();
        assertThat(CollectionSqlSupport.typeCompatible("NUMERIC(12,2)", "NUMERIC(12,4)")).isFalse();
        assertThat(CollectionSqlSupport.typeCompatible("NUMERIC(12,2)", "NUMERIC")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("TEXT", "TEXT")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("TEXT", "VARCHAR(64)")).isFalse();
        // M10c: LONGTEXT expectation accepts legacy TEXT targets but never a
        // smaller text type; BIT widths must not silently narrow.
        assertThat(CollectionSqlSupport.typeCompatible("LONGTEXT", "LONGTEXT")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("LONGTEXT", "TEXT")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("LONGTEXT", "TINYTEXT")).isFalse();
        assertThat(CollectionSqlSupport.typeCompatible("LONGTEXT", "VARCHAR(64)")).isFalse();
        assertThat(CollectionSqlSupport.typeCompatible("BIT(8)", "BIT(8)")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("BIT(8)", "BIT(16)")).isTrue();
        assertThat(CollectionSqlSupport.typeCompatible("BIT(8)", "BIT(1)")).isFalse();
        assertThat(CollectionSqlSupport.typeCompatible("BIT(1)", "BIT")).isTrue();
    }

    @Test
    void detectsIdentifierLengthLimitsPerDialect() {
        assertThat(CollectionSqlSupport.identifierTooLong(PG, "a".repeat(63))).isFalse();
        assertThat(CollectionSqlSupport.identifierTooLong(PG, "a".repeat(64))).isTrue();
        assertThat(CollectionSqlSupport.identifierTooLong(PG, "中".repeat(21))).isFalse();
        assertThat(CollectionSqlSupport.identifierTooLong(PG, "中".repeat(22))).isTrue();
        assertThat(CollectionSqlSupport.identifierTooLong(MYSQL, "a".repeat(64))).isFalse();
        assertThat(CollectionSqlSupport.identifierTooLong(MYSQL, "a".repeat(65))).isTrue();
        assertThat(CollectionSqlSupport.isSupportedType(PG)).isTrue();
        assertThat(CollectionSqlSupport.isSupportedType(MYSQL)).isTrue();
        assertThat(CollectionSqlSupport.isSupportedType("HIVE")).isFalse();
    }

    @Test
    void mysqlCommentLiteralsEscapeBackslashesAndQuotesAgainstInjection() {
        String columnComment = "line1\\line2 ' OR 1=1 -- ";
        String tableComment = "x\\'); DROP TABLE victim; -- ";
        List<String> statements = CollectionSqlSupport.createTableStatements(
                MYSQL,
                "s",
                "t",
                List.of(new CollectionSqlSupport.ColumnSpec("c", "TEXT", columnComment)),
                tableComment);
        assertThat(statements).hasSize(1);
        String sql = statements.get(0);
        // Backslash is doubled (MySQL default escape char), then quotes are doubled.
        assertThat(sql).contains("`c` LONGTEXT COMMENT 'line1\\\\line2 '' OR 1=1 --'");
        // The whole injection payload stays inside the literal; no quote closes it early.
        assertThat(sql).endsWith("ENGINE=InnoDB COMMENT='x\\\\''); DROP TABLE victim; --'");
        assertThat(sql).doesNotContain("x\\'); DROP");
    }

    @Test
    void postgresCommentLiteralsKeepBackslashesAndDoubleQuotes() {
        // PostgreSQL default standard_conforming_strings: backslash is literal,
        // only single quotes are doubled (dialect-specific escaping).
        String comment = "C:\\temp\\o'neil";
        List<String> statements = CollectionSqlSupport.createTableStatements(
                PG,
                "s",
                "t",
                List.of(new CollectionSqlSupport.ColumnSpec("c", "TEXT", comment)),
                comment);
        assertThat(statements.get(1))
                .isEqualTo("COMMENT ON TABLE \"s\".\"t\" IS 'C:\\temp\\o''neil'");
        assertThat(statements.get(2))
                .isEqualTo("COMMENT ON COLUMN \"s\".\"t\".\"c\" IS 'C:\\temp\\o''neil'");
        assertThat(statements.get(1)).doesNotContain("C:\\\\temp");
    }
}
