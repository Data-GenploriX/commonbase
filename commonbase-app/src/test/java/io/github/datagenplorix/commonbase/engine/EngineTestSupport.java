package io.github.datagenplorix.commonbase.engine;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;

/**
 * JDBC helpers shared by the query engine tests. Every helper only creates and
 * removes rows owned by the test (unique code/username, explicit ids); nothing
 * deletes shared data or rows created by other suites.
 */
public final class EngineTestSupport {

    private EngineTestSupport() {
    }

    public static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Inserts a governance data source with an encrypted password (bypassing
     * the REST layer, which is not part of the engine tests).
     */
    public static long createDataSource(
            JdbcTemplate jdbcTemplate,
            PasswordCipher passwordCipher,
            String sourceType,
            String jdbcUrl,
            String username,
            String password,
            boolean enabled) {
        String code = unique("engine-src");
        Long id = jdbcTemplate.queryForObject(
                "insert into gov_data_source "
                        + "(code, name, source_type, jdbc_url, username, password_cipher, description, enabled, "
                        + "created_by, updated_by) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, 'engine-test', 'engine-test') returning id",
                Long.class,
                code,
                "Engine test source " + code,
                sourceType,
                jdbcUrl,
                username,
                passwordCipher.encrypt(password),
                "Phase 5 query engine test data source",
                enabled);
        if (id == null) {
            throw new IllegalStateException("failed to create test data source");
        }
        return id;
    }

    /**
     * Removes a test data source and the audit rows written for it.
     */
    public static void deleteDataSource(JdbcTemplate jdbcTemplate, long sourceId) {
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'data_source' and resource_id = ?",
                String.valueOf(sourceId));
        jdbcTemplate.update("delete from gov_data_source where id = ?", sourceId);
    }

    /**
     * Inserts a system user used as the data permission subject of a test.
     */
    public static long insertUser(JdbcTemplate jdbcTemplate, String username) {
        Long id = jdbcTemplate.queryForObject(
                "insert into sys_user (username, password_hash, display_name, enabled) "
                        + "values (?, 'not-used-by-engine-tests', 'Engine Test User', true) returning id",
                Long.class,
                username);
        if (id == null) {
            throw new IllegalStateException("failed to create test user");
        }
        return id;
    }

    /**
     * Removes the test user and the audit rows written under its actor name.
     */
    public static void deleteUser(JdbcTemplate jdbcTemplate, long userId, String username) {
        jdbcTemplate.update("delete from audit_log where actor = ?", username);
        jdbcTemplate.update("delete from sys_user_role where user_id = ?", userId);
        jdbcTemplate.update("delete from sys_user where id = ?", userId);
    }

    public static long insertRole(JdbcTemplate jdbcTemplate, String code) {
        Long id = jdbcTemplate.queryForObject(
                "insert into sys_role (code, name, enabled) values (?, ?, true) returning id",
                Long.class,
                code,
                "Engine Test Role " + code);
        if (id == null) {
            throw new IllegalStateException("failed to create test role");
        }
        return id;
    }

    public static void assignRole(JdbcTemplate jdbcTemplate, long userId, long roleId) {
        jdbcTemplate.update("insert into sys_user_role (user_id, role_id) values (?, ?)", userId, roleId);
    }

    public static void deleteRole(JdbcTemplate jdbcTemplate, long roleId) {
        jdbcTemplate.update("delete from sys_user_role where role_id = ?", roleId);
        jdbcTemplate.update("delete from sys_role where id = ?", roleId);
    }

    /**
     * Inserts a data permission policy. {@code maskType} must be {@code null}
     * for DENY and NULL/PARTIAL for MASK (enforced by the table constraint).
     */
    public static long insertPolicy(
            JdbcTemplate jdbcTemplate,
            String subjectType,
            String subjectId,
            String resourceType,
            String resourceId,
            String action,
            String effect,
            String maskType) {
        Long id = jdbcTemplate.queryForObject(
                "insert into data_permission_policy "
                        + "(subject_type, subject_id, resource_type, resource_id, action, effect, mask_type, "
                        + "enabled, created_by, updated_by) "
                        + "values (?, ?, ?, ?, ?, ?, ?, true, 'engine-test', 'engine-test') returning id",
                Long.class,
                subjectType,
                subjectId,
                resourceType,
                resourceId,
                action,
                effect,
                maskType);
        if (id == null) {
            throw new IllegalStateException("failed to create test policy");
        }
        return id;
    }

    public static void deletePolicy(JdbcTemplate jdbcTemplate, long policyId) {
        jdbcTemplate.update("delete from data_permission_policy where id = ?", policyId);
    }

    /**
     * Audit rows written under one actor, oldest first.
     */
    public static List<AuditRow> audits(JdbcTemplate jdbcTemplate, String actor) {
        return jdbcTemplate.query(
                "select actor, action, result, detail, resource_type, resource_id, request_id, ip "
                        + "from audit_log where actor = ? order by id",
                (resultSet, rowNum) -> new AuditRow(
                        resultSet.getString("actor"),
                        resultSet.getString("action"),
                        resultSet.getString("result"),
                        resultSet.getString("detail"),
                        resultSet.getString("resource_type"),
                        resultSet.getString("resource_id"),
                        resultSet.getString("request_id"),
                        resultSet.getString("ip")),
                actor);
    }

    public record AuditRow(
            String actor,
            String action,
            String result,
            String detail,
            String resourceType,
            String resourceId,
            String requestId,
            String ip) {
    }
}
