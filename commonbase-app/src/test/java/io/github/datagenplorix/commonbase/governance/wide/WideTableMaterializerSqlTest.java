package io.github.datagenplorix.commonbase.governance.wide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Dialect SQL rendering checks for the PostgreSQL/MySQL wide-table
 * materializer that can be verified without a MySQL server: identifier limits,
 * temporary-table wrapping, comment escaping and the atomic MySQL switch.
 */
class WideTableMaterializerSqlTest {

    @Test
    void normalizesSupportedTargetTypesOnly() {
        assertThat(WideTableMaterializer.normalizeTargetType("postgresql")).isEqualTo("POSTGRESQL");
        assertThat(WideTableMaterializer.normalizeTargetType(" MySQL ")).isEqualTo("MYSQL");
        assertThatThrownBy(() -> WideTableMaterializer.normalizeTargetType("HIVE"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("POSTGRESQL and MYSQL");
        assertThatThrownBy(() -> WideTableMaterializer.normalizeTargetType(" "))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void enforcesDialectIdentifierLimits() {
        String maxPg = "t".repeat(63);
        WideTableMaterializer.validateTargetNames("POSTGRESQL", maxPg, maxPg);
        assertThatThrownBy(() -> WideTableMaterializer.validateTargetNames(
                "POSTGRESQL", "s".repeat(64), "t"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("63 bytes");
        // Multibyte characters count as UTF-8 bytes for PostgreSQL.
        assertThatThrownBy(() -> WideTableMaterializer.validateTargetNames(
                "POSTGRESQL", "s", "表".repeat(22)))
                .isInstanceOf(BadRequestException.class);

        String maxMysql = "t".repeat(64);
        WideTableMaterializer.validateTargetNames("MYSQL", maxMysql, maxMysql);
        assertThatThrownBy(() -> WideTableMaterializer.validateTargetNames(
                "MYSQL", "s".repeat(65), "t"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("64 characters");
        assertThatThrownBy(() -> WideTableMaterializer.validateTargetNames("MYSQL", " ", "t"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> WideTableMaterializer.validateTargetNames("MYSQL", "s", null))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void wrapsTheDefinitionSqlAsASubqueryForBothDialects() {
        assertThat(WideTableMaterializer.createTableSql(
                "\"wide_tgt\".\"__cbwt_abc\"", "select id from t", true))
                .isEqualTo("CREATE TABLE \"wide_tgt\".\"__cbwt_abc\" AS SELECT * FROM (select id from t"
                        + "\n) AS \"__cb_wide_src\"");
        assertThat(WideTableMaterializer.createTableSql(
                "`wide_tgt`.`__cbwt_abc`", "select id from t", false))
                .isEqualTo("CREATE TABLE `wide_tgt`.`__cbwt_abc` ENGINE=InnoDB AS SELECT * FROM (select id from t"
                        + "\n) AS `__cb_wide_src`");
    }

    @Test
    void escapesCommentsPerDialectAndAppliesThemBeforeTheSwitch() {
        assertThat(WideTableMaterializer.pgLiteral("it's")).isEqualTo("'it''s'");
        assertThat(WideTableMaterializer.mysqlLiteral("a\\b'c")).isEqualTo("'a\\\\b''c'");
        assertThat(WideTableMaterializer.mysqlTableCommentSql("`db`.`t`", "it's"))
                .isEqualTo("ALTER TABLE `db`.`t` COMMENT = 'it''s'");
        assertThat(WideTableMaterializer.mysqlColumnCommentSql(
                "`db`.`t`", "email", "varchar(128)", "客户'邮箱"))
                .isEqualTo("ALTER TABLE `db`.`t` MODIFY COLUMN `email` varchar(128) NULL"
                        + " COMMENT '客户''邮箱'");
    }

    @Test
    void buildsAnAtomicMysqlRenameSwitch() {
        assertThat(WideTableMaterializer.mysqlSwitchSql(
                true, "`db`.`target`", "`db`.`tmp`", "`db`.`old`"))
                .isEqualTo("RENAME TABLE `db`.`target` TO `db`.`old`, `db`.`tmp` TO `db`.`target`");
        assertThat(WideTableMaterializer.mysqlSwitchSql(
                false, "`db`.`target`", "`db`.`tmp`", "`db`.`old`"))
                .isEqualTo("RENAME TABLE `db`.`tmp` TO `db`.`target`");
    }

    @Test
    void sanitizesFailureMessagesWithoutCredentials() {
        String sanitized = WideTableMaterializer.sanitize(
                "connection failed password=secret123\n  user=commonbase\tpassword:topsecret");
        assertThat(sanitized).doesNotContain("secret123", "topsecret");
        assertThat(sanitized).contains("password=***");
        assertThat(WideTableMaterializer.sanitize("x".repeat(2000))).hasSize(1000);
    }

    @Test
    void keepsOnlySqlStateForTargetDatabaseFailures() {
        SQLException withSecret = new SQLException(
                "invalid input syntax: SECRET_DATA password=hunter2", "22P02");
        assertThat(WideTableMaterializer.sqlStateSummary("wide-table materialization failed", withSecret))
                .isEqualTo("wide-table materialization failed (SQLState 22P02)")
                .doesNotContain("SECRET_DATA")
                .doesNotContain("hunter2");
        assertThat(WideTableMaterializer.sqlStateSummary(
                "failed to inspect wide-table target", new SQLException("password=secret")))
                .isEqualTo("failed to inspect wide-table target (SQLState unknown)");
        assertThat(WideTableMaterializer.sqlStateSummary(
                "x", new SQLException("msg", "22P02; DROP")))
                .isEqualTo("x (SQLState 22P02DROP)");
        assertThat(WideTableMaterializer.sqlStateSummary(
                "x", new SQLException("msg", "1234567890123456")))
                .isEqualTo("x (SQLState 123456789012)");
    }

    @Test
    void targetStatementsAlwaysGetAFiniteQueryTimeout() {
        assertThat(WideTableMaterializer.statementTimeoutSeconds(null)).isEqualTo(3600);
        assertThat(WideTableMaterializer.statementTimeoutSeconds(0)).isEqualTo(3600);
        assertThat(WideTableMaterializer.statementTimeoutSeconds(-5)).isEqualTo(3600);
        assertThat(WideTableMaterializer.statementTimeoutSeconds(45)).isEqualTo(45);
        assertThat(WideTableMaterializer.statementTimeoutSeconds(3600)).isEqualTo(3600);
    }
}
