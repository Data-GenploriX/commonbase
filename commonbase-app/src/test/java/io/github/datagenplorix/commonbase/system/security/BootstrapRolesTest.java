package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class BootstrapRolesTest {

    @Test
    void emptyOrBlankConfigurationDefaultsToAdmin() {
        assertThat(BootstrapRoles.normalize(null)).containsExactly("ADMIN");
        assertThat(BootstrapRoles.normalize(List.of())).containsExactly("ADMIN");
        assertThat(BootstrapRoles.normalize(Arrays.asList(" ", ",", "ROLE_"))).containsExactly("ADMIN");
        assertThat(BootstrapRoles.requireAdmin(List.of())).containsExactly("ADMIN");
    }

    @Test
    void stripsOptionalRolePrefixCaseInsensitivelyAndCanonicalizesAdmin() {
        assertThat(BootstrapRoles.normalize(List.of(
                "role_admin", " ROLE_ADMIN ", "Admin,ANALYST", "ROLE_ANALYST", "ROLE_OPERATOR")))
                .containsExactly("ADMIN", "ANALYST", "OPERATOR");
        assertThat(BootstrapRoles.requireAdmin(List.of("role_admin"))).containsExactly("ADMIN");
        assertThat(BootstrapRoles.requireAdmin(List.of("ROLE_ADMIN", "operator")))
                .containsExactly("ADMIN", "operator");
    }

    @Test
    void rejectsRolesWithoutAdmin() {
        assertThatThrownBy(() -> BootstrapRoles.requireAdmin(List.of("ANALYST", "OPERATOR")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("commonbase.security.bootstrap.roles must include ADMIN")
                .hasMessageContaining("configured roles: [ANALYST, OPERATOR]");
        assertThatThrownBy(() -> BootstrapRoles.requireAdmin(List.of("ROLE_ANALYST")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must include ADMIN");
    }

    @Test
    void rejectsInvalidRoleCodes() {
        assertThatThrownBy(() -> BootstrapRoles.normalize(List.of("A".repeat(65))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("longer than 64 characters");
        assertThatThrownBy(() -> BootstrapRoles.normalize(List.of("BAD ROLE")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whitespace or control characters");
        assertThatThrownBy(() -> BootstrapRoles.requireAdmin(List.of("ROLE_ADMIN", "BAD\tROLE")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whitespace or control characters");
    }
}
