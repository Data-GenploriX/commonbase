-- v1 hardening (M14): close database-integrity gaps that are safe for existing
-- data. The product version pointers and the pending-application uniqueness
-- rule are enforced by the services today; these constraints make the database
-- a second line of defence. Supporting indexes back the new foreign keys and
-- the existing unindexed foreign-key columns.
--
-- Deliberately NOT added here:
--   * gov_quality_result.run_id -> gov_quality_check_run.run_id: the quality
--     read-model tests seed result rows directly, and historical result rows
--     may predate batch run rows; adding this FK could break existing data and
--     test fixtures. Only its index is added.
--   * cross-product pointer validation / status CHECKs: these would reject
--     legacy rows or require application-level migration; the services already
--     validate them and fail closed.

-- 1. mkt_product version pointers: no dangling version ids.
-- Versions are normally deleted only through the owning product, and the API
-- already verifies that a pointed version belongs to the same product. A
-- simple FK with ON DELETE SET NULL keeps legacy/test cleanup order working
-- (the market test cleanup deletes versions before products) without
-- rewriting or deleting existing product rows.
ALTER TABLE mkt_product
    ADD CONSTRAINT fk_mkt_product_pending_version
        FOREIGN KEY (pending_version_id) REFERENCES mkt_product_version (id) ON DELETE SET NULL,
    ADD CONSTRAINT fk_mkt_product_published_version
        FOREIGN KEY (published_version_id) REFERENCES mkt_product_version (id) ON DELETE SET NULL;

COMMENT ON CONSTRAINT fk_mkt_product_pending_version ON mkt_product IS
    '待审核版本必须是 mkt_product_version 中存在的版本；版本删除时置空，具体产品归属由服务层校验';
COMMENT ON CONSTRAINT fk_mkt_product_published_version ON mkt_product IS
    '已发布版本必须是 mkt_product_version 中存在的版本；版本删除时置空，具体产品归属由服务层校验';

CREATE INDEX idx_mkt_product_pending_version ON mkt_product (pending_version_id);
CREATE INDEX idx_mkt_product_published_version ON mkt_product (published_version_id);

-- 2. At most one PENDING application per applicant/product.
-- ApplicationService serializes creation with a product row lock; this partial
-- unique index is the database-level backstop.
CREATE UNIQUE INDEX uk_mkt_application_pending
    ON mkt_product_application (product_id, applicant)
    WHERE status = 'PENDING';

-- 3. Supporting indexes for foreign-key columns that had no leading index.
CREATE INDEX idx_sys_user_role_role ON sys_user_role (role_id);
CREATE INDEX idx_sys_resource_parent ON sys_resource (parent_id);
CREATE INDEX idx_sys_role_resource_resource ON sys_role_resource (resource_id);
CREATE INDEX idx_gov_metadata_sync_run_source ON gov_metadata_sync_run (source_id);
CREATE INDEX idx_gov_asset_target_source ON gov_asset (target_source_id);
CREATE INDEX idx_gov_classification_assignment_class
    ON gov_classification_assignment (classification_id);
CREATE INDEX idx_gov_quality_rule_column ON gov_quality_rule (column_id);
CREATE INDEX idx_mkt_product_version_dataset ON mkt_product_version (dataset_id);

-- 4. Quality results are queried and retained by run id; keep that lookup
-- indexed even though no FK is added here (see file header).
CREATE INDEX idx_gov_quality_result_run ON gov_quality_result (run_id);
