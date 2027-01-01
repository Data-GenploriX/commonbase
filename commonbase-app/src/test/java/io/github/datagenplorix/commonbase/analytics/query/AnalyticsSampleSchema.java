package io.github.datagenplorix.commonbase.analytics.query;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Real PostgreSQL sample schema for Phase 6 analytics tests. Every object
 * (schema, tables, view, columns) carries a comment and is dropped after each
 * test. {@code customers} covers strings, numbers, NULLs, empty strings,
 * embedded quotes/commas/newlines and a formula-looking value so filters,
 * masking and CSV neutralization can be verified; {@code orders} adds a date
 * column for typed filters.
 */
public final class AnalyticsSampleSchema {

    public static final String SCHEMA = "analytics_sample";

    private AnalyticsSampleSchema() {
    }

    public static void create(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + SCHEMA + " cascade");
        jdbcTemplate.execute("create schema " + SCHEMA);
        jdbcTemplate.execute("comment on schema " + SCHEMA
                + " is 'Phase 6 analytics test sample schema'");

        jdbcTemplate.execute("create table " + SCHEMA + ".customers ("
                + "id bigint not null, "
                + "name varchar(64) not null, "
                + "phone varchar(32), "
                + "email varchar(128), "
                + "balance numeric(12,2) not null, "
                + "status varchar(16) not null, "
                + "note text, "
                + "constraint pk_analytics_sample_customers primary key (id))");
        jdbcTemplate.execute("comment on table " + SCHEMA + ".customers is '分析数据集测试客户表'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.id is '客户主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.name is '客户名称'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.phone is '客户手机号'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.email is '客户邮箱'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.balance is '账户余额'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.status is '客户状态'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.note is '备注'");

        jdbcTemplate.execute("create table " + SCHEMA + ".orders ("
                + "id bigint not null, "
                + "customer_id bigint not null, "
                + "amount numeric(12,2) not null, "
                + "order_date date not null, "
                + "comment varchar(128), "
                + "constraint pk_analytics_sample_orders primary key (id))");
        jdbcTemplate.execute("comment on table " + SCHEMA + ".orders is '分析数据集测试订单表'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.id is '订单主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.customer_id is '客户主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.amount is '订单金额'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.order_date is '下单日期'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.comment is '订单备注'");

        jdbcTemplate.execute("create view " + SCHEMA + ".customer_contacts as "
                + "select id, name, email from " + SCHEMA + ".customers");
        jdbcTemplate.execute("comment on view " + SCHEMA + ".customer_contacts is '客户联系方式视图'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customer_contacts.id is '客户主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customer_contacts.name is '客户名称'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customer_contacts.email is '客户邮箱'");

        String customerInsert = "insert into " + SCHEMA + ".customers "
                + "(id, name, phone, email, balance, status, note) values (?, ?, ?, ?, ?, ?, ?)";
        jdbcTemplate.update(customerInsert, 1L, "Alice", "13800138000", "alice@example.com",
                new java.math.BigDecimal("12345.67"), "active", "plain");
        jdbcTemplate.update(customerInsert, 2L, "Bob", "13900139000", "bob@example.com",
                new java.math.BigDecimal("12.34"), "inactive", null);
        jdbcTemplate.update(customerInsert, 3L, "C, \"quoted\"", "13700137000", "carol@example.com",
                new java.math.BigDecimal("0.00"), "active", "line1\nline2");
        jdbcTemplate.update(customerInsert, 4L, "Dave", null, "dave@example.com",
                new java.math.BigDecimal("100.00"), "active", "x");
        jdbcTemplate.update(customerInsert, 5L, "Eve", "13600136000", "eve@example.com",
                new java.math.BigDecimal("5.00"), "pending", "=SUM(A1)");

        String orderInsert = "insert into " + SCHEMA + ".orders "
                + "(id, customer_id, amount, order_date, comment) values (?, ?, ?, ?, ?)";
        jdbcTemplate.update(orderInsert, 101L, 1L, new java.math.BigDecimal("50.00"),
                java.sql.Date.valueOf("2024-01-02"), "first");
        jdbcTemplate.update(orderInsert, 102L, 1L, new java.math.BigDecimal("70.50"),
                java.sql.Date.valueOf("2024-02-03"), "second");
        jdbcTemplate.update(orderInsert, 103L, 2L, new java.math.BigDecimal("20.00"),
                java.sql.Date.valueOf("2024-02-04"), null);
    }

    public static void drop(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + SCHEMA + " cascade");
    }
}
