package io.github.datagenplorix.commonbase.system.rbac;

import java.util.List;

/**
 * One node of the menu tree returned by {@code GET /api/v1/auth/me}.
 */
public record MenuNode(
        long id,
        Long parentId,
        String code,
        String name,
        String type,
        String path,
        int sortOrder,
        List<MenuNode> children) {
}
