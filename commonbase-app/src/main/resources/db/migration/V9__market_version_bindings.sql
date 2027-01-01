-- Phase 8 hardening: freeze the approved field -> physical column binding into
-- each immutable product version, and expose export-action field metadata for
-- FILE products. Existing versions without a binding snapshot fail closed.

ALTER TABLE mkt_product_version
    ADD COLUMN field_bindings TEXT;

COMMENT ON COLUMN mkt_product_version.field_bindings IS '版本字段绑定快照 JSON 数组：fieldId、fieldName、sourceColumnId、dataType；发布后与当前数据集字段映射不一致时交付 fail-closed';
