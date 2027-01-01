package io.github.datagenplorix.commonbase.system.security;

/**
 * Namespace rules for Spring Security role authorities.
 *
 * <p>Role authorities are derived as {@code ROLE_ + role code} and are trusted
 * by delegation checks (for example {@code hasAuthority('ROLE_ADMIN')} and
 * {@code AuditContext.admin()}). Resource permission codes are also emitted as
 * authorities, so a resource code starting with {@code ROLE_} would collide
 * with the role namespace and could forge the built-in administrator
 * authority. Such resource codes are therefore reserved for roles.</p>
 */
public final class RoleAuthorityNamespace {

    /** Prefix used by Spring Security for role authorities. */
    public static final String ROLE_PREFIX = "ROLE_";

    private RoleAuthorityNamespace() {
    }

    /**
     * @return {@code true} when the code starts with {@code ROLE_}
     *         (case-insensitive), meaning it belongs to the role authority
     *         namespace rather than to resource permission codes
     */
    public static boolean isReservedPermissionCode(String code) {
        return code != null && code.regionMatches(true, 0, ROLE_PREFIX, 0, ROLE_PREFIX.length());
    }
}
