package io.github.datagenplorix.commonbase.system.resource;

import java.util.List;

public record ResourceView(
        long id,
        Long parentId,
        String code,
        String name,
        String type,
        String path,
        String method,
        int sortOrder,
        boolean enabled,
        List<ResourceView> children) {
}
