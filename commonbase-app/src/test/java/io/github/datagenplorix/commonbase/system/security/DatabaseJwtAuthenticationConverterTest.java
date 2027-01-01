package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import io.github.datagenplorix.commonbase.system.rbac.AccessSnapshot;
import io.github.datagenplorix.commonbase.system.rbac.RbacService;
import io.github.datagenplorix.commonbase.system.rbac.RoleRef;

/**
 * B1 defense in depth: even if a legacy/rogue {@code ROLE_*} resource row
 * existed, permission codes must not become role authorities. Only real roles
 * may mint {@code ROLE_<role code>} authorities.
 */
class DatabaseJwtAuthenticationConverterTest {

    private final RbacService rbacService = mock(RbacService.class);
    private final DatabaseJwtAuthenticationConverter converter = new DatabaseJwtAuthenticationConverter(rbacService);

    @Test
    void resourcePermissionCodesCannotMintRoleAuthorities() {
        when(rbacService.loadAccess("mallory")).thenReturn(Optional.of(new AccessSnapshot(
                2L,
                "mallory",
                "Mallory",
                true,
                List.of(new RoleRef(2L, "OPERATOR", "Operator")),
                List.of("ROLE_ADMIN", "role_admin", "Role_Admin", "ROLE_", "system:user:read"))));

        AbstractAuthenticationToken authentication = converter.convert(jwt("mallory"));

        assertThat(authentication.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_OPERATOR", "system:user:read");
    }

    @Test
    void adminRoleStillGetsTheRoleAdminAuthority() {
        when(rbacService.loadAccess("root")).thenReturn(Optional.of(new AccessSnapshot(
                1L,
                "root",
                "Root",
                true,
                List.of(new RoleRef(1L, "ADMIN", "Administrator")),
                List.of("system:user:read"))));

        AbstractAuthenticationToken authentication = converter.convert(jwt("root"));

        assertThat(authentication.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_ADMIN", "system:user:read");
    }

    @Test
    void disabledOrMissingUserRaisesAccountUnavailableWithVerifiedUsername() {
        when(rbacService.loadAccess("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> converter.convert(jwt("ghost")))
                .isInstanceOf(AccountUnavailableException.class)
                .hasMessage("User is disabled or no longer exists")
                .satisfies(exception ->
                        assertThat(((AccountUnavailableException) exception).username()).isEqualTo("ghost"));
    }

    private static Jwt jwt(String subject) {
        return Jwt.withTokenValue("test-token")
                .header("alg", "HS256")
                .subject(subject)
                .build();
    }
}
