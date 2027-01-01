package io.github.datagenplorix.commonbase.app;

import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;
import io.github.datagenplorix.commonbase.system.user.SysUser;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

/**
 * Shared setup for API tests. It guarantees that the {@code test-admin}
 * account exists even when the test database was first initialized by another
 * test context with a different bootstrap administrator (for example the
 * policy tests or the CI environment).
 */
abstract class Phase2ApiTestBase {

    @Autowired
    protected TestRestTemplate restTemplate;

    @Autowired
    private SysUserRepository userRepository;

    @Autowired
    private SysRoleRepository roleRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void ensureTestAdminAccount() {
        if (userRepository.findByUsername(ApiTestSupport.ADMIN_USERNAME).isPresent()) {
            return;
        }
        SysRole adminRole = roleRepository.findByCode("ADMIN")
                .orElseGet(() -> roleRepository.saveAndFlush(new SysRole("ADMIN", "系统管理员", true)));
        SysUser admin = new SysUser(
                ApiTestSupport.ADMIN_USERNAME,
                passwordEncoder.encode(ApiTestSupport.ADMIN_PASSWORD),
                "Test Administrator",
                true);
        admin.setRoles(new LinkedHashSet<>(List.of(adminRole)));
        userRepository.saveAndFlush(admin);
    }
}
