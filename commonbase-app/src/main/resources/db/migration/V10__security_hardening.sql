-- v1 hardening (B1): resource permission codes share Spring Security's authority
-- namespace. A code starting with ROLE_ (case-insensitive, ignoring leading
-- whitespace) would collide with role authorities such as ROLE_ADMIN and could
-- be used to forge the administrator authority. ResourceService rejects these
-- codes before writing; this constraint is the database-level backstop.
--
-- Existing seed and test data use colon-separated codes (for example
-- system:user:read, menu:system, governance:source:read), so no existing row
-- violates the constraint. Existing installations that already contain a
-- ROLE_* resource code must review and rename/remove it before applying V10.

ALTER TABLE sys_resource
    ADD CONSTRAINT ck_sys_resource_code_reserved_role_prefix
    CHECK (code !~* '^[[:space:]]*role_');

COMMENT ON CONSTRAINT ck_sys_resource_code_reserved_role_prefix ON sys_resource IS
    '资源权限编码不得以 ROLE_ 开头（不区分大小写，忽略前导空白），避免与角色 authority 命名空间冲突导致权限提升';
