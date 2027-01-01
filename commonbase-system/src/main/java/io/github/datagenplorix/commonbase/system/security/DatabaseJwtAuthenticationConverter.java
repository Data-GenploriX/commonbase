package io.github.datagenplorix.commonbase.system.security;

import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.system.rbac.AccessSnapshot;
import io.github.datagenplorix.commonbase.system.rbac.RbacService;
import io.github.datagenplorix.commonbase.system.rbac.RoleRef;

/**
 * Converts a verified JWT into an authentication whose authorities come from
 * the current database state, not from token claims.
 *
 * <p>Every authenticated request reloads the user, their roles and their
 * permissions. A user that no longer exists or is disabled fails
 * authentication, which results in HTTP 401. Changing roles, role-resource
 * grants or enabling/disabling resources therefore takes effect on the next
 * request without waiting for the token to expire.</p>
 */
@Component
public class DatabaseJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final RbacService rbacService;

    public DatabaseJwtAuthenticationConverter(RbacService rbacService) {
        this.rbacService = rbacService;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        String username = jwt.getSubject();
        AccessSnapshot access = rbacService.loadAccess(username)
                .filter(AccessSnapshot::enabled)
                .orElseThrow(() -> new AccountUnavailableException(username));
        Set<GrantedAuthority> authorities = new LinkedHashSet<>();
        for (String permission : access.permissions()) {
            // Defense in depth: resource permission codes must never mint a
            // role authority (for example a legacy ROLE_ADMIN resource code).
            // ResourceService and the sys_resource constraint already reject
            // this namespace; ignoring it here keeps ROLE_ADMIN trustworthy
            // for @PreAuthorize and AuditContext.admin() even if such a row
            // ever reaches the database.
            if (RoleAuthorityNamespace.isReservedPermissionCode(permission)) {
                continue;
            }
            authorities.add(new SimpleGrantedAuthority(permission));
        }
        for (RoleRef role : access.roles()) {
            authorities.add(new SimpleGrantedAuthority(RoleAuthorityNamespace.ROLE_PREFIX + role.code()));
        }
        JwtAuthenticationToken authentication = new JwtAuthenticationToken(jwt, authorities, access.username());
        authentication.setDetails(access);
        return authentication;
    }
}
