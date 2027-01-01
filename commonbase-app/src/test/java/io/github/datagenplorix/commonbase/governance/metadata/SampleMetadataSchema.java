package io.github.datagenplorix.commonbase.governance.metadata;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Real PostgreSQL sample schema used by the metadata sync tests. Every table
 * and column created here carries a comment, as required by the repository
 * database standards. {@code orders} has a primary key, a unique constraint,
 * an explicit index, a default value and a comment; {@code customers} can be
 * dropped/restored to exercise inactive/reactivation semantics;
 * {@code events} is a partitioned table; {@code v_order_summary} is a view and
 * {@code mv_order_stats} is a materialized view.
 */
public final class SampleMetadataSchema {

    public static final String SCHEMA = "gov_a_sample";

    private SampleMetadataSchema() {
    }

    public static void create(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + SCHEMA + " cascade");
        jdbcTemplate.execute("create schema " + SCHEMA);
        jdbcTemplate.execute("comment on schema " + SCHEMA
                + " is 'Phase 4A metadata sync test sample schema'");
        jdbcTemplate.execute("create table " + SCHEMA + ".orders ("
                + "id bigint not null, "
                + "order_no varchar(64) not null, "
                + "amount numeric(12,2) not null default 0, "
                + "note text, "
                + "created_at timestamptz not null default now(), "
                + "constraint pk_orders primary key (id), "
                + "constraint uk_orders_order_no unique (order_no))");
        jdbcTemplate.execute("comment on table " + SCHEMA + ".orders is '订单表'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.id is '订单主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.order_no is '订单号'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.amount is '订单金额'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.note is '备注'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".orders.created_at is '创建时间'");
        jdbcTemplate.execute("create index idx_orders_created_at on " + SCHEMA + ".orders (created_at)");
        createCustomers(jdbcTemplate);
        jdbcTemplate.execute("create table " + SCHEMA + ".events ("
                + "id bigint not null, "
                + "event_type varchar(32) not null, "
                + "created_at timestamptz not null default now(), "
                + "constraint pk_events primary key (id, created_at)) "
                + "partition by range (created_at)");
        jdbcTemplate.execute("comment on table " + SCHEMA + ".events is '事件表（分区表）'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".events.id is '事件主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".events.event_type is '事件类型'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".events.created_at is '事件时间'");
        jdbcTemplate.execute("create view " + SCHEMA + ".v_order_summary as "
                + "select id as order_id, order_no, amount from " + SCHEMA + ".orders");
        jdbcTemplate.execute("comment on view " + SCHEMA + ".v_order_summary is '订单汇总视图'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".v_order_summary.order_id is '订单主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".v_order_summary.order_no is '订单号'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".v_order_summary.amount is '订单金额'");
        jdbcTemplate.execute("create materialized view " + SCHEMA + ".mv_order_stats as "
                + "select order_no, amount from " + SCHEMA + ".orders");
        jdbcTemplate.execute("comment on materialized view " + SCHEMA + ".mv_order_stats is '金额统计物化视图'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".mv_order_stats.order_no is '订单号'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".mv_order_stats.amount is '订单金额'");
    }

    public static void dropCustomers(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop table if exists " + SCHEMA + ".customers");
    }

    public static void createCustomers(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("create table " + SCHEMA + ".customers ("
                + "id bigint not null, "
                + "name varchar(128) not null, "
                + "email varchar(255), "
                + "constraint pk_customers primary key (id))");
        jdbcTemplate.execute("comment on table " + SCHEMA + ".customers is '客户表'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.id is '客户主键'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.name is '客户名称'");
        jdbcTemplate.execute("comment on column " + SCHEMA + ".customers.email is '客户邮箱'");
        jdbcTemplate.execute("create index idx_customers_email on " + SCHEMA + ".customers (email)");
    }

    public static void drop(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.execute("drop schema if exists " + SCHEMA + " cascade");
    }
}
