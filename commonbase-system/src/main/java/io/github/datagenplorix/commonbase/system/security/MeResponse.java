package io.github.datagenplorix.commonbase.system.security;

import java.util.List;

import io.github.datagenplorix.commonbase.system.rbac.MenuNode;

public record MeResponse(
        long id,
        String username,
        String displayName,
        boolean enabled,
        List<String> roles,
        List<String> permissions,
        List<MenuNode> menus) {
}
