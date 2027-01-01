package io.github.datagenplorix.commonbase.engine;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Real PostgreSQL sample schema for Phase 5 query execution tests. Every
 * database object and column carries a comment and the schema is dropped after
 * each test, as required by the repository database standards.
 *
 * <p>The {@code customers} rows cover plain strings, numbers, empty strings,
 * {@code NULL}s, a one-character value, a two-character value, embedded
 * commas/quotes and a newline so CSV escaping and {@code PARTIAL} masking can
 * be verified.</p>
 */
public final class EngineSampleSchema {

    public static final String SCHEMA = "engine_sample";

    private EngineSampleSchema() {
    }

    public static void create(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + SCHEMA + " cascade");
        jdbcTemplate.execute("create schema " + SCHEMA);
        jdbcTemplate.execute("comment on schema " + SCHEMA
                + " is 'Phase 5 query engine test sample schema'");
        jdbcTemplate.execute("create table " + SCHEMA + ".customers ("
                + "id bigint not null, "
                + "name varchar(64) not null, "
                + "phone varchar(32), "
                + "email varchar(128), "
                + "balance numeric(12,2) not null, "
                + "note text, "
                + "constraint pk_engine_sample_customers primary key (id))");
        jdbcTemplate.execute("comment on table " + SCHEMA + ".customers is '引擎查询测试客户表'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.id is '客户主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.name is '客户名称'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.phone is '客户手机号'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.email is '客户邮箱'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.balance is '账户余额'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.note is '备注'");
        insertCustomers(jdbcTemplate);
    }

    public static void insertCustomers(JdbcTemplate jdbcTemplate) {
        String insert = "insert into " + SCHEMA + ".customers (id, name, phone, email, balance, note) "
                + "values (?, ?, ?, ?, ?, ?)";
        jdbcTemplate.update(insert, 1L, "Alice", "13800138000", "alice@example.com",
                new java.math.BigDecimal("12345.67"), "plain");
        jdbcTemplate.update(insert, 2L, "Bob", "ab", "", new java.math.BigDecimal("12.34"), null);
        jdbcTemplate.update(insert, 3L, "C, \"quoted\"", "x", "中文@example.com",
                new java.math.BigDecimal("1.00"), "line1\nline2");
        jdbcTemplate.update(insert, 4L, "D", null, "d@example.com",
                new java.math.BigDecimal("0.00"), "x");
        jdbcTemplate.update(insert, 5L, "Eve", "", "eve@example.com",
                new java.math.BigDecimal("100.00"), null);
    }

    public static void drop(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + SCHEMA + " cascade");
    }
}
