-- V11 (M4): data policy configuration menu entry.
-- Append-only migration: adds the MENU resource for the data policy UI under "系统管理".
-- The API permission resources system:policy:read/create/update/delete already exist (V2, ids 22-25);
-- no API, table or evaluator changes are made here. ADMIN automatically receives every enabled
-- resource; other roles must be granted the new MENU and the four system:policy:* API resources
-- through the role management UI. The resource is inserted without an explicit id so the existing
-- sys_resource id sequence (already advanced by later menu seeds) is used and cannot conflict.

INSERT INTO sys_resource (parent_id, code, name, type, path, method, sort_order, enabled)
SELECT parent.id,
       'menu:system:data-policies',
       '数据策略',
       'MENU',
       '/system/data-policies',
       NULL,
       60,
       TRUE
FROM sys_resource parent
WHERE parent.code = 'menu:system'
  AND NOT EXISTS (
      SELECT 1 FROM sys_resource existing WHERE existing.code = 'menu:system:data-policies'
  );
