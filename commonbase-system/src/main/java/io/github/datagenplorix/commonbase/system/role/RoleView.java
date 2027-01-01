package io.github.datagenplorix.commonbase.system.role;

import java.time.Instant;
import java.util.List;

public record RoleView(
        long id,
        String code,
        String name,
        boolean enabled,
        List<Long> resourceIds,
        Instant createdAt,
        Instant updatedAt) {
}
