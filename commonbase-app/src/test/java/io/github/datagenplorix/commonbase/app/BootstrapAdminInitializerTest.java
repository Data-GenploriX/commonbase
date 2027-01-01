package io.github.datagenplorix.commonbase.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BootstrapAdminInitializer;
import io.github.datagenplorix.commonbase.system.security.SecurityProperties;
import io.github.datagenplorix.commonbase.system.user.SysUser;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

@Phase2IntegrationTest
@Transactional
class BootstrapAdminInitializerTest {

    @Autowired
    private BootstrapAdminInitializer initializer;

    @Autowired
    private SysUserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SysRoleRepository roleRepository;

    @Autowired
    private AuditService auditService;

    @Test
    void createsFirstAdminOnlyWhenNoUsersExist() {
        userRepository.deleteAll();
        userRepository.flush();
        assertThat(userRepository.count()).isZero();

        initializer.initialize();

        SysUser admin = userRepository.findByUsername("test-admin").orElseThrow();
        assertThat(admin.isEnabled()).isTrue();
        assertThat(admin.getDisplayName()).isEqualTo("Test Administrator");
        assertThat(passwordEncoder.matches("test-password", admin.getPasswordHash())).isTrue();
        assertThat(admin.getRoles()).extracting(SysRole::getCode).contains("ADMIN");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from audit_log where action = 'BOOTSTRAP_ADMIN_CREATE'"
                        + " and actor = 'bootstrap' and resource_id = ?",
                Long.class,
                String.valueOf(admin.getId()))).isEqualTo(1L);
        long countAfterFirstRun = userRepository.count();
        assertThat(countAfterFirstRun).isEqualTo(1L);

        initializer.initialize();

        assertThat(userRepository.count()).isEqualTo(countAfterFirstRun);
        assertThat(userRepository.findByUsername("test-admin").orElseThrow().getId()).isEqualTo(admin.getId());
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from audit_log where action = 'BOOTSTRAP_ADMIN_CREATE'"
                        + " and actor = 'bootstrap' and resource_id = ?",
                Long.class,
                String.valueOf(admin.getId()))).isEqualTo(1L);
    }

    @Test
    void bootstrapRolesWithoutAdminFailBeforeCreatingAnyUserOrRole() {
        userRepository.deleteAll();
        userRepository.flush();
        BootstrapAdminInitializer restricted = new BootstrapAdminInitializer(
                bootstrapProperties(List.of("ANALYST")),
                userRepository,
                roleRepository,
                passwordEncoder,
                auditService);

        assertThatThrownBy(restricted::initialize)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("commonbase.security.bootstrap.roles must include ADMIN");
        assertThat(userRepository.count()).isZero();
    }

    @Test
    void bootstrapRolesAcceptRolePrefixAndCanonicalizeAdmin() {
        userRepository.deleteAll();
        userRepository.flush();
        BootstrapAdminInitializer custom = new BootstrapAdminInitializer(
                bootstrapProperties(List.of("role_admin", "ROLE_ANALYST")),
                userRepository,
                roleRepository,
                passwordEncoder,
                auditService);

        custom.initialize();

        SysUser admin = userRepository.findByUsername("test-admin").orElseThrow();
        assertThat(admin.getRoles()).extracting(SysRole::getCode)
                .containsExactlyInAnyOrder("ADMIN", "ANALYST");
        assertThat(userRepository.count()).isEqualTo(1L);
    }

    private static SecurityProperties bootstrapProperties(List<String> roles) {
        return new SecurityProperties(
                new SecurityProperties.Jwt(
                        "commonbase", "test-only-commonbase-jwt-secret-0123456789abcdef", Duration.ofHours(1)),
                new SecurityProperties.Bootstrap(
                        "test-admin", "test-password", "Test Administrator", roles));
    }
}
