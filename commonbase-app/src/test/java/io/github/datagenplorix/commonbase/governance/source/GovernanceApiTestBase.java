package io.github.datagenplorix.commonbase.governance.source;

import java.util.LinkedHashSet;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;
import io.github.datagenplorix.commonbase.system.user.SysUser;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

/**
 * Shared setup for governance API tests. It guarantees that the
 * {@code test-admin} account exists even when the test database was first
 * initialized by a context with different bootstrap settings.
 */
public abstract class GovernanceApiTestBase {

    @Autowired
    protected TestRestTemplate restTemplate;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    private SysUserRepository userRepository;

    @Autowired
    private SysRoleRepository roleRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private boolean createdTestAdmin;

    @BeforeEach
    void ensureTestAdminAccount() {
        if (userRepository.findByUsername(GovernanceTestSupport.ADMIN_USERNAME).isPresent()) {
            return;
        }
        SysRole adminRole = roleRepository.findByCode("ADMIN")
                .orElseGet(() -> roleRepository.saveAndFlush(new SysRole("ADMIN", "系统管理员", true)));
        SysUser admin = new SysUser(
                GovernanceTestSupport.ADMIN_USERNAME,
                passwordEncoder.encode(GovernanceTestSupport.ADMIN_PASSWORD),
                "Test Administrator",
                true);
        admin.setRoles(new LinkedHashSet<>(List.of(adminRole)));
        userRepository.saveAndFlush(admin);
        createdTestAdmin = true;
    }

    /**
     * Removes the {@code test-admin} account only when this base created it,
     * i.e. when the shared test database had no such account beforehand. The
     * account is shared infrastructure for the Phase 2/3 suites, so an
     * existing account is never touched.
     */
    @AfterEach
    void removeTestAdminAccountCreatedByThisBase() {
        if (!createdTestAdmin) {
            return;
        }
        createdTestAdmin = false;
        jdbcTemplate.update(
                "delete from audit_log where actor = ?", GovernanceTestSupport.ADMIN_USERNAME);
        jdbcTemplate.update(
                "delete from sys_user where username = ?", GovernanceTestSupport.ADMIN_USERNAME);
    }
}
