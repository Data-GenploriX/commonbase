package io.github.datagenplorix.commonbase.system.user;

import java.time.Instant;
import java.util.List;

public record UserView(
        long id,
        String username,
        String displayName,
        boolean enabled,
        List<RoleSummary> roles,
        Instant createdAt,
        Instant updatedAt) {

    public record RoleSummary(long id, String code, String name) {
    }
}
