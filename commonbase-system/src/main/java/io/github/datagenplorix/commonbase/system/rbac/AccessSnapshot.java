package io.github.datagenplorix.commonbase.system.rbac;

import java.util.List;

/**
 * Authorization state of one database user at one point in time. It is rebuilt
 * from the database on every authenticated request so that disabling a user,
 * role or resource takes effect immediately.
 *
 * @param roles only enabled roles assigned to the user
 * @param permissions sorted, deduplicated codes of enabled resources the user
 *        may use; ADMIN roles imply every enabled resource
 */
public record AccessSnapshot(
        long id,
        String username,
        String displayName,
        boolean enabled,
        List<RoleRef> roles,
        List<String> permissions) {
}
