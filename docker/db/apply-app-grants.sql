-- Runtime role privileges for commonbase (PostgreSQL 16).
--
-- Run as the migration owner (POSTGRES_USER, the role that owns the objects).
-- Idempotent. The runtime role is fixed to `commonbase_app`.
--
-- Model:
--   * future tables/sequences created by the migration owner: app gets DML
--     (SELECT/INSERT/UPDATE/DELETE) and sequence USAGE/SELECT, never TRUNCATE
--     or DDL;
--   * existing tables/sequences: reset the app grants, then grant the same DML;
--   * audit_log: app gets SELECT + INSERT only (no UPDATE/DELETE/TRUNCATE);
--   * flyway_schema_history: no access for the app (Flyway runs as owner).
\set ON_ERROR_STOP on

-- No runtime DDL: keep schema public usable but not creatable.
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
REVOKE CREATE ON SCHEMA public FROM commonbase_app;
GRANT USAGE ON SCHEMA public TO commonbase_app;

-- Objects created later by Flyway (running as the migration owner) become
-- usable by the runtime role without a manual grant. audit_log is tightened
-- explicitly by the block below after Flyway creates it.
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO commonbase_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO commonbase_app;

-- Reset and re-grant privileges on objects that already exist. Resetting first
-- makes sure no stale TRUNCATE/DDL grant survives a previous manual change.
REVOKE ALL PRIVILEGES ON ALL TABLES IN SCHEMA public FROM commonbase_app;
REVOKE ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public FROM commonbase_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO commonbase_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO commonbase_app;

DO $grants$
BEGIN
    -- Audit log is append-only for the application: reads plus inserts only.
    -- The owner/DBA retains maintenance access; this is least privilege for the
    -- runtime account, not WORM or tamper-evidence.
    IF to_regclass('public.audit_log') IS NOT NULL THEN
        REVOKE ALL PRIVILEGES ON TABLE public.audit_log FROM commonbase_app;
        GRANT SELECT, INSERT ON TABLE public.audit_log TO commonbase_app;
    END IF;

    -- Flyway owns its history table; the runtime role must never read or write it.
    IF to_regclass('public.flyway_schema_history') IS NOT NULL THEN
        REVOKE ALL PRIVILEGES ON TABLE public.flyway_schema_history FROM commonbase_app;
    END IF;
END
$grants$;
