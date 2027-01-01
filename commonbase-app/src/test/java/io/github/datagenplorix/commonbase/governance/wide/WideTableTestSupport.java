package io.github.datagenplorix.commonbase.governance.wide;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;

/**
 * JDBC fixtures for Phase 7 wide-table materialization tests. Every schema,
 * table and column is commented; the test data source points at the real test
 * PostgreSQL database so materialization and the following metadata sync run
 * against a real engine.
 */
final class WideTableTestSupport {

    static final String SRC_SCHEMA = "wide_src";
    static final String TGT_SCHEMA = "wide_tgt";

    private WideTableTestSupport() {
    }

    static void createSourceSchema(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + SRC_SCHEMA + " cascade");
        jdbcTemplate.execute("create schema " + SRC_SCHEMA);
        jdbcTemplate.execute("comment on schema " + SRC_SCHEMA
                + " is 'Phase 7 wide-table build source schema'");
        jdbcTemplate.execute("create table " + SRC_SCHEMA + ".customers_src ("
                + "id bigint not null, "
                + "name varchar(64) not null, "
                + "email varchar(128), "
                + "phone varchar(32), "
                + "constraint pk_wide_src_customers primary key (id))");
        jdbcTemplate.execute("comment on table " + SRC_SCHEMA + ".customers_src is '宽表来源客户表'");
        jdbcTemplate.execute("comment on column " + SRC_SCHEMA + ".customers_src.id is '客户主键'");
        jdbcTemplate.execute("comment on column " + SRC_SCHEMA + ".customers_src.name is '客户名称'");
        jdbcTemplate.execute("comment on column " + SRC_SCHEMA + ".customers_src.email is '客户邮箱'");
        jdbcTemplate.execute("comment on column " + SRC_SCHEMA + ".customers_src.phone is '客户手机号'");

        jdbcTemplate.execute("create table " + SRC_SCHEMA + ".orders_src ("
                + "id bigint not null, "
                + "customer_id bigint not null, "
                + "amount numeric(12,2) not null, "
                + "constraint pk_wide_src_orders primary key (id))");
        jdbcTemplate.execute("comment on table " + SRC_SCHEMA + ".orders_src is '宽表来源订单表'");
        jdbcTemplate.execute("comment on column " + SRC_SCHEMA + ".orders_src.id is '订单主键'");
        jdbcTemplate.execute("comment on column " + SRC_SCHEMA + ".orders_src.customer_id is '客户主键'");
        jdbcTemplate.execute("comment on column " + SRC_SCHEMA + ".orders_src.amount is '订单金额'");

        jdbcTemplate.update("insert into " + SRC_SCHEMA + ".customers_src (id, name, email, phone)"
                + " values (1, 'Alice', 'alice@example.com', '13800138000')");
        jdbcTemplate.update("insert into " + SRC_SCHEMA + ".customers_src (id, name, email, phone)"
                + " values (2, 'Bob', 'bob@example.com', null)");
        jdbcTemplate.update("insert into " + SRC_SCHEMA + ".customers_src (id, name, email, phone)"
                + " values (3, 'Carol', 'carol@example.com', '13700137000')");
        jdbcTemplate.update("insert into " + SRC_SCHEMA + ".orders_src (id, customer_id, amount)"
                + " values (101, 1, 50.00), (102, 1, 70.50), (103, 2, 20.00), (104, 3, 10.00)");
    }

    static void createTargetSchema(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + TGT_SCHEMA + " cascade");
        jdbcTemplate.execute("create schema " + TGT_SCHEMA);
        jdbcTemplate.execute("comment on schema " + TGT_SCHEMA
                + " is 'Phase 7 wide-table build target schema'");
    }

    static void dropSchemas(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + TGT_SCHEMA + " cascade");
        jdbcTemplate.execute("drop schema if exists " + SRC_SCHEMA + " cascade");
    }

    static long insertPostgresSource(
            JdbcTemplate jdbcTemplate,
            PasswordCipher passwordCipher,
            String jdbcUrl,
            String username,
            String password,
            String code) {
        Long id = jdbcTemplate.queryForObject(
                "insert into gov_data_source (code, name, source_type, jdbc_url, username, password_cipher,"
                        + " description, enabled, created_by, updated_by)"
                        + " values (?, ?, 'POSTGRESQL', ?, ?, ?, ?, true, 'wide-test', 'wide-test')"
                        + " returning id",
                Long.class,
                code,
                "Wide table test source " + code,
                jdbcUrl,
                username,
                passwordCipher.encrypt(password),
                "Phase 7 wide table test data source");
        if (id == null) {
            throw new IllegalStateException("failed to create wide table test data source");
        }
        return id;
    }

    static long insertHiveSource(JdbcTemplate jdbcTemplate, String code) {
        Long id = jdbcTemplate.queryForObject(
                "insert into gov_data_source (code, name, source_type, jdbc_url, username, password_cipher,"
                        + " description, enabled, created_by, updated_by)"
                        + " values (?, ?, 'HIVE', 'jdbc:hive2://localhost:10000/default', 'hive',"
                        + " 'v1:test-only-cipher', 'Phase 7 unsupported target source', true,"
                        + " 'wide-test', 'wide-test') returning id",
                Long.class,
                code,
                "Hive source " + code);
        if (id == null) {
            throw new IllegalStateException("failed to create Hive test data source");
        }
        return id;
    }

    record PhysicalAsset(UUID assetId, Map<String, UUID> columns) {
    }

    static PhysicalAsset insertPhysicalAsset(
            JdbcTemplate jdbcTemplate,
            long sourceId,
            String code,
            String schema,
            String table,
            String assetType,
            List<String[]> columns) {
        UUID assetId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into gov_asset (id, asset_type, code, name, description, source_id, schema_name,"
                        + " physical_name, enabled, active, version, created_by, created_at, updated_by, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, true, true, 0, 'wide-test', current_timestamp,"
                        + " 'wide-test', current_timestamp)",
                assetId,
                assetType,
                code,
                table,
                "Phase 7 wide table test physical asset",
                sourceId,
                schema,
                table);
        Map<String, UUID> columnIds = new LinkedHashMap<>();
        int ordinal = 0;
        for (String[] column : columns) {
            UUID columnId = UUID.randomUUID();
            jdbcTemplate.update(
                    "insert into gov_column (id, asset_id, name, physical_name, ordinal_position, data_type,"
                            + " nullable, active, created_at, updated_at)"
                            + " values (?, ?, ?, ?, ?, ?, true, true, current_timestamp, current_timestamp)",
                    columnId,
                    assetId,
                    column[0],
                    column[0],
                    ++ordinal,
                    column[1]);
            columnIds.put(column[0], columnId);
        }
        return new PhysicalAsset(assetId, columnIds);
    }

    /** Removes a model/wide-table asset, its fields, lineage and build history. */
    static void cleanupModelAsset(JdbcTemplate jdbcTemplate, UUID assetId) {
        jdbcTemplate.update(
                "delete from gov_quality_rule where asset_id = ?"
                        + " or column_id in (select id from gov_column where asset_id = ?)",
                assetId,
                assetId);
        jdbcTemplate.update(
                "delete from gov_lineage_edge"
                        + " where (source_type = 'ASSET' and source_id = ?)"
                        + " or (target_type = 'ASSET' and target_id = ?)"
                        + " or (source_type = 'COLUMN' and source_id in"
                        + "     (select id from gov_column where asset_id = ?))"
                        + " or (target_type = 'COLUMN' and target_id in"
                        + "     (select id from gov_column where asset_id = ?))",
                assetId,
                assetId,
                assetId,
                assetId);
        jdbcTemplate.update(
                "delete from gov_classification_assignment"
                        + " where (target_type = 'ASSET' and target_id = ?)"
                        + " or (target_type = 'COLUMN' and target_id in"
                        + "     (select id from gov_column where asset_id = ?))",
                assetId,
                assetId);
        jdbcTemplate.update("delete from gov_wide_table_build where asset_id = ?", assetId);
        jdbcTemplate.update("delete from gov_column where asset_id = ?", assetId);
        jdbcTemplate.update("delete from gov_asset where id = ?", assetId);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'model' and resource_id = ?",
                assetId.toString());
    }

    /**
     * Removes a test data source with its physical assets/columns (including
     * assets created by the metadata sync of a materialized target), sync runs
     * and related audit rows. Model assets and datasets referencing them must
     * be removed first.
     */
    static void cleanupSource(JdbcTemplate jdbcTemplate, long sourceId) {
        List<String> assetIds = jdbcTemplate.queryForList(
                "select id::text from gov_asset where source_id = ?", String.class, sourceId);
        for (String assetId : assetIds) {
            jdbcTemplate.update(
                    "delete from gov_classification_assignment where target_type = 'ASSET'"
                            + " and target_id = ?::uuid",
                    assetId);
            jdbcTemplate.update(
                    "delete from gov_classification_assignment where target_type = 'COLUMN'"
                            + " and target_id in (select id from gov_column where asset_id = ?::uuid)",
                    assetId);
            jdbcTemplate.update("delete from gov_asset_index where asset_id = ?::uuid", assetId);
            jdbcTemplate.update(
                    "delete from audit_log where resource_type = 'asset' and resource_id = ?", assetId);
            jdbcTemplate.update("delete from gov_column where asset_id = ?::uuid", assetId);
            jdbcTemplate.update("delete from gov_asset where id = ?::uuid", assetId);
        }
        jdbcTemplate.update("delete from gov_metadata_sync_run where source_id = ?", sourceId);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'data_source' and resource_id = ?",
                String.valueOf(sourceId));
        jdbcTemplate.update("delete from gov_data_source where id = ?", sourceId);
    }

    static void cleanupScheduler(JdbcTemplate jdbcTemplate, String taskCode) {
        jdbcTemplate.update(
                "delete from sched_task_run_log where run_id in"
                        + " (select run_id from sched_task_run where task_code = ?)",
                taskCode);
        jdbcTemplate.update("delete from sched_task_run where task_code = ?", taskCode);
        jdbcTemplate.update("delete from sched_task_definition where code = ?", taskCode);
        jdbcTemplate.update(
                "delete from audit_log where resource_type = 'scheduler_task' and resource_id = ?",
                taskCode);
    }

    static Map<String, Object> field(String name, String dataType, String description, UUID... sourceColumns) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", name);
        field.put("dataType", dataType);
        field.put("description", description);
        field.put("sourceColumnIds", new ArrayList<>(List.of(sourceColumns)));
        return field;
    }
}
