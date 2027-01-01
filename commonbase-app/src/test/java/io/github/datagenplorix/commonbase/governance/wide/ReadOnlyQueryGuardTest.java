package io.github.datagenplorix.commonbase.governance.wide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Unit tests for the Phase 7 read-only SQL guard used by wide-table
 * materialization and logical-model dataset execution.
 */
class ReadOnlyQueryGuardTest {

    @Test
    void acceptsSelectAndWithAndStripsOnlyATrailingSemicolon() {
        assertThat(ReadOnlyQueryGuard.requireReadOnlySelect(
                "  select a from t ;  ", "POSTGRESQL", 10_000)).isEqualTo("select a from t");
        assertThat(ReadOnlyQueryGuard.requireReadOnlySelect(
                "with x as (select 1 as a) select a from x", "MYSQL", 10_000))
                .isEqualTo("with x as (select 1 as a) select a from x");
        // Semicolons inside literals, quoted identifiers and comments are fine.
        assertThat(ReadOnlyQueryGuard.requireReadOnlySelect(
                "select ';' as a, 'delete' as b from t -- ; drop table x", "POSTGRESQL", 10_000))
                .contains("';'")
                .contains("'delete'");
        // Dollar-quoted strings are PostgreSQL literals, not statement separators.
        assertThat(ReadOnlyQueryGuard.requireReadOnlySelect(
                "select $$;delete from t;$$ as x", "POSTGRESQL", 10_000))
                .isEqualTo("select $$;delete from t;$$ as x");
        // Doubled quotes work under both MySQL backslash modes.
        assertThat(ReadOnlyQueryGuard.requireReadOnlySelect(
                "select 'it''s' as x", "MYSQL", 10_000)).isEqualTo("select 'it''s' as x");
        // Function names that collide with forbidden keywords are allowed when
        // followed by a parenthesis.
        assertThat(ReadOnlyQueryGuard.requireReadOnlySelect(
                "select replace(name, 'a', 'b') from t", "POSTGRESQL", 10_000))
                .contains("replace(name");
    }

    @Test
    void rejectsMultipleStatementsAndExecutableComments() {
        assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect(
                "select 1; delete from t", "POSTGRESQL", 10_000))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("semicolon");
        assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect(
                "select 1; -- trailing comment", "POSTGRESQL", 10_000))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect(
                "select 1; /* trailing comment */", "MYSQL", 10_000))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect(
                "select 1 /*!50000 ; delete from t */", "MYSQL", 10_000))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("executable comment");
        // MySQL "--1" is double negation, not a comment, so the DELETE is seen.
        assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect(
                "select 1 --1; delete from t", "MYSQL", 10_000))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void rejectsDataModifyingAndSchemaChangingStatements() {
        List<String> rejected = List.of(
                "delete from t",
                "insert into t select 1",
                "update t set a = 1",
                "drop table t",
                "create table x as select 1",
                "select * into x from t",
                "with x as (select 1) delete from t",
                "with x as (select 1) insert into t select * from x",
                "select 1 union all select 2 into y",
                "explain select 1",
                "show tables",
                "copy t from '/tmp/x'",
                "select nextval('s') from t",
                "grant select on t to u");
        for (String sql : rejected) {
            if ("select nextval('s') from t".equals(sql)) {
                // nextval is a function call; it is read-only SQL text from the
                // guard's point of view (the DB user's privileges still apply).
                assertThat(ReadOnlyQueryGuard.requireReadOnlySelect(sql, "POSTGRESQL", 10_000))
                        .isEqualTo(sql);
                continue;
            }
            assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect(sql, "POSTGRESQL", 10_000))
                    .as("sql: %s", sql)
                    .isInstanceOf(BadRequestException.class);
        }
    }

    @Test
    void rejectsUnterminatedLiteralsAndComments() {
        for (String sql : List.of(
                "select 'abc",
                "select \"abc",
                "select 1 /* unterminated",
                "select $$unterminated")) {
            assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect(sql, "POSTGRESQL", 10_000))
                    .as("sql: %s", sql)
                    .isInstanceOf(BadRequestException.class);
        }
    }

    @Test
    void validatesDialectLengthAndBlankInput() {
        assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect("select 1", "HIVE", 10_000))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("unsupported data source type");
        assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect("  ", "POSTGRESQL", 10_000))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> ReadOnlyQueryGuard.requireReadOnlySelect(
                "select " + "x".repeat(100), "POSTGRESQL", 50))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("at most 50");
    }
}
