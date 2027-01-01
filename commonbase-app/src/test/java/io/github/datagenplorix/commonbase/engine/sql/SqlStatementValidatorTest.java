package io.github.datagenplorix.commonbase.engine.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;

/**
 * Unit coverage of the dialect-aware read-only SQL guard: statement families,
 * multi-statement rejection, DML/DDL keyword rejection (including data-modifying
 * CTEs and {@code SELECT ... INTO}), executable comments, dialect-specific
 * string/comment lexing (PostgreSQL backslash and dollar-quote rules, MySQL
 * {@code --}/{@code #}/nested comment rules and both backslash modes, Hive /
 * Impala backslash strings, Spark 2 non-nesting versus Spark 3+/4 nesting
 * comments, both Spark {@code escapedStringLiterals} modes and rejected raw
 * string literals), {@code DESCRIBE ANALYZE}/DML rejection and function-call
 * exceptions.
 */
class SqlStatementValidatorTest {

    private static final int MAX_LENGTH = 65_536;
    private static final Set<SqlStatementKind> ALL = EnumSet.allOf(SqlStatementKind.class);
    private static final Set<SqlStatementKind> POSTGRESQL_ALLOWED = EnumSet.of(
            SqlStatementKind.SELECT,
            SqlStatementKind.WITH,
            SqlStatementKind.SHOW,
            SqlStatementKind.EXPLAIN);

    @Test
    void acceptsSupportedReadOnlyStatementsInEveryDialect() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertThat(SqlStatementValidator.validate("select 1", dialect, ALL, MAX_LENGTH))
                    .as("%s select", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            assertThat(SqlStatementValidator.validate(
                    "  -- leading comment\n /* block */ SeLeCt 1;", dialect, ALL, MAX_LENGTH))
                    .as("%s comments", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            assertThat(SqlStatementValidator.validate(
                    "with recent as (select 1 as id) select id from recent", dialect, ALL, MAX_LENGTH))
                    .as("%s with", dialect)
                    .isEqualTo(SqlStatementKind.WITH);
            assertThat(SqlStatementValidator.validate("show tables", dialect, ALL, MAX_LENGTH))
                    .as("%s show", dialect)
                    .isEqualTo(SqlStatementKind.SHOW);
            assertThat(SqlStatementValidator.validate("describe sales.orders", dialect, ALL, MAX_LENGTH))
                    .as("%s describe", dialect)
                    .isEqualTo(SqlStatementKind.DESCRIBE);
            assertThat(SqlStatementValidator.validate("explain select 1", dialect, ALL, MAX_LENGTH))
                    .as("%s explain", dialect)
                    .isEqualTo(SqlStatementKind.EXPLAIN);
        }
    }

    @Test
    void acceptsTrailingSemicolonsAndSemicolonsInLiteralsOrComments() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertThat(SqlStatementValidator.validate("select 1;;", dialect, ALL, MAX_LENGTH))
                    .as("%s trailing semicolons", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            assertThat(SqlStatementValidator.validate("select 'a;b' as x;", dialect, ALL, MAX_LENGTH))
                    .as("%s semicolon in string", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            assertThat(SqlStatementValidator.validate("select 1 /* ; drop table x */", dialect, ALL, MAX_LENGTH))
                    .as("%s semicolon in comment", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            assertThat(SqlStatementValidator.validate("select 1 -- ; delete from t\n", dialect, ALL, MAX_LENGTH))
                    .as("%s semicolon in line comment", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
        }
    }

    @Test
    void keywordsInsideStringsAndQuotedIdentifiersAreIgnored() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertThat(SqlStatementValidator.validate(
                    "select 'delete from x; drop table y' as note, \"update\" as \"insert\" from t",
                    dialect, ALL, MAX_LENGTH)).as("%s quoted keywords", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            if (dialect.backtickIdentifiers()) {
                assertThat(SqlStatementValidator.validate(
                        "select `delete` as x from t", dialect, ALL, MAX_LENGTH))
                        .as("%s backtick identifier", dialect)
                        .isEqualTo(SqlStatementKind.SELECT);
            }
            assertThat(SqlStatementValidator.validate(
                    "select update_time, insert_count, deleted_flag from t", dialect, ALL, MAX_LENGTH))
                    .as("%s keyword prefixes", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            assertThat(SqlStatementValidator.validate(
                    "select 'a''b; delete from t' as doubled_quote", dialect, ALL, MAX_LENGTH))
                    .as("%s doubled quote", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
        }
    }

    @Test
    void functionCallsNamedLikeWriteKeywordsAreAllowed() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertThat(SqlStatementValidator.validate(
                    "select replace(name, 'a', 'x'), truncate(amount, 2), insert(name, 1, 1, 'z') from t",
                    dialect, ALL, MAX_LENGTH)).as("%s function calls", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
        }
    }

    @Test
    void showAndDescribeAllowTheirOwnSyntaxButStillRejectMultipleStatements() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertThat(SqlStatementValidator.validate("show create table sales.orders", dialect, ALL, MAX_LENGTH))
                    .as("%s show create", dialect)
                    .isEqualTo(SqlStatementKind.SHOW);
            assertThat(SqlStatementValidator.validate("describe extended sales.orders", dialect, ALL, MAX_LENGTH))
                    .as("%s describe extended", dialect)
                    .isEqualTo(SqlStatementKind.DESCRIBE);
            assertInvalid("show create table t; drop table t", dialect);
        }
    }

    @Test
    void statementFamiliesNotAllowedByTheEngineAreRejected() {
        assertThat(SqlStatementValidator.validate(
                "select 1", SqlDialect.POSTGRESQL, POSTGRESQL_ALLOWED, MAX_LENGTH))
                .isEqualTo(SqlStatementKind.SELECT);
        assertThatThrownBy(() -> SqlStatementValidator.validate(
                "describe engine_sample.customers", SqlDialect.POSTGRESQL, POSTGRESQL_ALLOWED, MAX_LENGTH))
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL))
                .hasMessageContaining("DESCRIBE");
        assertThatThrownBy(() -> SqlStatementValidator.validate(
                "select 1", SqlDialect.POSTGRESQL, Set.of(), MAX_LENGTH))
                .isInstanceOf(QueryException.class)
                .hasMessageContaining("no read-only statement type");
    }

    @Test
    void rejectsDmlDdlAndAdministrativeStatements() {
        for (String sql : new String[] {
                "insert into t (id) values (1)",
                "update t set x = 1",
                "delete from t where id = 1",
                "merge into t using s on t.id = s.id when matched then delete",
                "replace into t values (1)",
                "drop table t",
                "create table t (id int)",
                "alter table t add column c int",
                "truncate table t",
                "rename table t to t2",
                "grant select on t to public",
                "revoke select on t from public",
                "copy t to '/tmp/out.csv'",
                "call do_something()",
                "do $$ begin delete from t; end $$",
                "vacuum t",
                "load data infile '/tmp/x' into table t",
                "set role admin",
                "show tables; delete from t",
                "select load_file('/etc/passwd')"
        }) {
            for (SqlDialect dialect : SqlDialect.values()) {
                assertInvalid(sql, dialect);
            }
        }
    }

    @Test
    void rejectsDataModifyingCteExplainAnalyzeDmlAndSelectInto() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertInvalid("with x as (delete from t returning id) select * from x", dialect);
            assertInvalid("with x as (insert into t (id) select 1 returning id) select * from x", dialect);
            assertInvalid("with x as (update t set x = 1 returning id) select * from x", dialect);
            assertInvalid("explain analyze insert into t (id) values (1)", dialect);
            assertInvalid("explain analyze delete from t", dialect);
            assertInvalid("select id into new_table from t", dialect);
            assertInvalid("select id into outfile '/tmp/x' from t", dialect);
        }
    }

    @Test
    void rejectsMultipleStatements() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertInvalid("select 1; select 2", dialect);
            assertInvalid("select 1; drop table t", dialect);
            assertInvalid("show tables; select 1", dialect);
            assertInvalid("; select 1", dialect);
            assertInvalid("select 1; -- comment\n delete from t", dialect);
        }
    }

    @Test
    void rejectsExecutableCommentsInEveryDialect() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertInvalid("select 1 /*!50000 , (select 2) */", dialect);
            assertInvalid("select 1 /*!50000 ; delete from t */", dialect);
            assertInvalid("select 1 /*M!100000 ; drop table t */", dialect);
        }
    }

    @Test
    void postgresBackslashIsNotAnEscapeInOrdinaryStringsButIsInEscapeStrings() {
        // Ordinary string ends at the quote after the backslash, so the rest is
        // real SQL (semicolon + DELETE) and must be rejected.
        assertInvalid("select 'a\\'; delete from t; --'", SqlDialect.POSTGRESQL);
        assertInvalid("select 'it\\'s; drop table x' as x", SqlDialect.POSTGRESQL);
        // E'...' strings do treat backslash as an escape, so this is one string.
        assertThat(validate("select E'it\\'s; drop table x' as escaped", SqlDialect.POSTGRESQL))
                .isEqualTo(SqlStatementKind.SELECT);
        assertThat(validate("select e'it\\'s; drop table x' as escaped", SqlDialect.POSTGRESQL))
                .isEqualTo(SqlStatementKind.SELECT);
    }

    @Test
    void postgresDollarQuotedStringsAndNestedCommentsAreHonoured() {
        assertThat(validate("select $$; delete from t$$ as x", SqlDialect.POSTGRESQL))
                .isEqualTo(SqlStatementKind.SELECT);
        assertThat(validate("select $tag$ ; drop table t $tag$ as x", SqlDialect.POSTGRESQL))
                .isEqualTo(SqlStatementKind.SELECT);
        // PostgreSQL block comments nest: the whole text is one comment.
        assertThat(validate("select 1 /* /* */ ; delete from t; */", SqlDialect.POSTGRESQL))
                .isEqualTo(SqlStatementKind.SELECT);
    }

    @Test
    void postgresDashIsAlwaysACommentAndHashIsNot() {
        assertThat(validate("select 1--1; delete from t", SqlDialect.POSTGRESQL))
                .isEqualTo(SqlStatementKind.SELECT);
        assertInvalid("select 1 # ; delete from t\n", SqlDialect.POSTGRESQL);
    }

    @Test
    void mysqlDoubleDashOnlyStartsACommentWhenFollowedByWhitespace() {
        // "--1" is double negation in MySQL, so the DELETE is a second statement.
        assertInvalid("select 1--1; delete from t", SqlDialect.MYSQL);
        assertInvalid("select 1--x; delete from t", SqlDialect.MYSQL);
        // "-- " and "--\n" are comments in MySQL.
        assertThat(validate("select 1 -- ; delete from t", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.SELECT);
        // A comment ends at the newline, so the DELETE after it is real SQL.
        assertInvalid("select 1 --\n; delete from t", SqlDialect.MYSQL);
        assertInvalid("select 1-- comment\n; delete from t", SqlDialect.MYSQL);
        // A Unicode space does not make "--" a comment in MySQL.
        assertInvalid("select 1--\u2003; delete from t", SqlDialect.MYSQL);
    }

    @Test
    void mysqlHashLineCommentAndNonNestedBlockComments() {
        assertThat(validate("select 1 # ; delete from t\n", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.SELECT);
        assertThat(validate("select 1 # ; delete from t", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.SELECT);
        // MySQL does not nest block comments: the comment ends at the first */,
        // so the following "; delete from t;" is real SQL.
        assertInvalid("select 1 /* /* */ ; delete from t; -- */", SqlDialect.MYSQL);
        // Hive/Impala comments are not nested either. Spark is validated under
        // both Spark 2 (non-nested) and Spark 3+/4 (nested) comment modes, see
        // sparkValidatesSpark2NonNestedAndSpark3NestedCommentModes.
        for (SqlDialect dialect : new SqlDialect[] {
                SqlDialect.HIVE, SqlDialect.IMPALA}) {
            assertInvalid("select 1 /* /* */ ; delete from t; -- */", dialect);
        }
    }

    @Test
    void sparkValidatesSpark2NonNestedAndSpark3NestedCommentModes() {
        assertThat(SqlDialect.SPARK.validatesBothBlockCommentModes()).isTrue();
        assertThat(SqlDialect.SPARK.validatesBothBackslashModes()).isTrue();
        assertThat(SqlDialect.SPARK.lexingModes())
                .extracting(SqlDialect.LexMode::nestedBlockComments)
                .containsExactly(true, true, false, false);
        // Spark 2 (non-nesting): the first */ closes the comment, so the DELETE
        // is real SQL. Spark 3+/4 (ANSI nesting): the rest is one nested comment.
        // The guard must reject because the Spark 2 mode sees a second statement.
        assertInvalid("select 1 /* /* */ ; delete from t; -- */", SqlDialect.SPARK);
        // Spark 2 sees a comment followed by one string literal; Spark 3+/4 see
        // a nested comment followed by DROP TABLE. Validating only the Spark 2
        // mode would accept this bypass.
        assertInvalid("/* /* */ SELECT ' */ DROP TABLE t --'", SqlDialect.SPARK);
        assertInvalid("/* /* */ SELECT ' */ DELETE FROM t --'", SqlDialect.SPARK);
        // Harmless comments and quoted keywords pass in both comment modes.
        assertThat(validate("select 1 /* comment */", SqlDialect.SPARK))
                .isEqualTo(SqlStatementKind.SELECT);
        assertThat(validate("select 1 /* outer /* inner */ still outer */", SqlDialect.SPARK))
                .isEqualTo(SqlStatementKind.SELECT);
        assertThat(validate("select 'a;b' as x -- trailing ; drop table t\n", SqlDialect.SPARK))
                .isEqualTo(SqlStatementKind.SELECT);
    }

    @Test
    void sparkValidatesBothEscapedStringLiteralModes() {
        // Default Spark (escapedStringLiterals=false): the backslash escapes the
        // quote and the whole tail is one string. With
        // escapedStringLiterals=true the string ends after the backslash and the
        // DELETE/DROP becomes a second statement, so the query must be rejected.
        assertInvalid("select 'it\\'s; drop table x' as x", SqlDialect.SPARK);
        assertInvalid("select \"it\\\"s; drop table x\" as x", SqlDialect.SPARK);
        // Backslashes that do not escape a quote and doubled quotes are safe in
        // both modes.
        assertThat(validate("select 'C:\\\\path' as x", SqlDialect.SPARK))
                .isEqualTo(SqlStatementKind.SELECT);
        assertThat(validate("select 'it''s; drop table x' as x", SqlDialect.SPARK))
                .isEqualTo(SqlStatementKind.SELECT);
        // Ordinary escaped-quote SQL that stays harmless under both modes is
        // still accepted.
        assertThat(validate("select 'it\\'s fine' as x", SqlDialect.SPARK))
                .isEqualTo(SqlStatementKind.SELECT);
    }

    @Test
    void sparkRejectsRawStringLiteralsThatHideStatementsFromBackslashLexing() {
        // Spark raw literals (r'...'/R"...") do not process backslashes and end
        // at the first quote of their kind. Lexing them as regular escaped
        // strings would hide the second statement, so they are rejected.
        assertInvalid("select r'a\\' ; drop table t; --'", SqlDialect.SPARK);
        assertInvalid("select R'it\\'s; delete from t; --'", SqlDialect.SPARK);
        assertInvalid("select r\"a\\\" ; drop table t; --\"", SqlDialect.SPARK);
        assertInvalid("select R\"it\\\"s; delete from t; --\"", SqlDialect.SPARK);
        assertInvalid("/* /* */ select r'x' ; delete from t; -- */", SqlDialect.SPARK);
    }

    @Test
    void describeRejectsAnalyzeAndDmlKeywordsInsteadOfBeingBlanketExempt() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertInvalid("describe analyze", dialect);
            assertInvalid("describe analyze select 1", dialect);
            assertInvalid("describe select 1", dialect);
            assertInvalid("describe with x as (select 1) select * from x", dialect);
            assertInvalid("describe analyze update t set x = 1", dialect);
            assertInvalid("describe analyze delete from t", dialect);
            assertInvalid("describe analyze insert into t (id) values (1)", dialect);
            assertInvalid("describe update t set x = 1", dialect);
            assertInvalid("describe delete from t", dialect);
            assertInvalid("describe insert into t (id) values (1)", dialect);
            assertInvalid("describe drop table t", dialect);
        }
        // Legal table-structure descriptions (and SHOW's own CREATE syntax)
        // remain accepted.
        assertThat(validate("describe sales.orders", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.DESCRIBE);
        assertThat(validate("describe sales.orders phone", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.DESCRIBE);
        assertThat(validate("describe `update`", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.DESCRIBE);
        assertThat(validate("show create table sales.orders", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.SHOW);
    }

    @Test
    void mysqlIsValidatedUnderBothBackslashModes() {
        // Under NO_BACKSLASH_ESCAPES the string ends at the quote after the
        // backslash and the DELETE becomes a second statement: reject.
        assertInvalid("select 'a\\' ; delete from t; --'", SqlDialect.MYSQL);
        // A normal escaped quote stays valid under both modes.
        assertThat(validate("select 'it\\'s' as x", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.SELECT);
        assertThat(validate("select 'C:\\\\path' as x", SqlDialect.MYSQL))
                .isEqualTo(SqlStatementKind.SELECT);
    }

    @Test
    void mysqlDoesNotTreatDollarSignsAsDollarQuotes() {
        assertInvalid("select $$; delete from t; $$", SqlDialect.MYSQL);
        for (SqlDialect dialect : new SqlDialect[] {
                SqlDialect.HIVE, SqlDialect.SPARK, SqlDialect.IMPALA}) {
            assertInvalid("select $$; delete from t; $$", dialect);
        }
        assertThat(validate("select $$; delete from t$$ as x", SqlDialect.POSTGRESQL))
                .isEqualTo(SqlStatementKind.SELECT);
    }

    @Test
    void hiveAndImpalaBackslashEscapesStrings() {
        for (SqlDialect dialect : new SqlDialect[] {
                SqlDialect.HIVE, SqlDialect.IMPALA}) {
            assertThat(validate("select 'it\\'s; drop table x' as x", dialect))
                    .as("%s backslash string", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            assertThat(validate("select \"it\\\"s; drop table x\" as x", dialect))
                    .as("%s backslash double quote string", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
            // Outside strings the dialect's -- comment applies.
            assertThat(validate("select 1--1; delete from t", dialect))
                    .as("%s dash comment", dialect)
                    .isEqualTo(SqlStatementKind.SELECT);
        }
    }

    @Test
    void rejectsBlankOrOversizedSql() {
        for (SqlDialect dialect : SqlDialect.values()) {
            assertInvalid(null, dialect);
            assertInvalid("", dialect);
            assertInvalid("   -- only a comment\n", dialect);
            assertInvalid("select 1 /*" + "x".repeat(MAX_LENGTH) + "*/", dialect);
            assertThatThrownBy(() -> SqlStatementValidator.validate("select 1", dialect, ALL, 5))
                    .isInstanceOf(QueryException.class)
                    .hasMessageContaining("maximum length");
        }
    }

    private static SqlStatementKind validate(String sql, SqlDialect dialect) {
        return SqlStatementValidator.validate(sql, dialect, ALL, MAX_LENGTH);
    }

    private static void assertInvalid(String sql, SqlDialect dialect) {
        assertThatThrownBy(() -> SqlStatementValidator.validate(sql, dialect, ALL, MAX_LENGTH))
                .as("SQL should be rejected for %s: %s", dialect, sql)
                .isInstanceOf(QueryException.class)
                .satisfies(exception -> assertThat(((QueryException) exception).code())
                        .isEqualTo(QueryError.INVALID_SQL));
    }
}
