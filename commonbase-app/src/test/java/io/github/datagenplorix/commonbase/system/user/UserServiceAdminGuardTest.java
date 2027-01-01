package io.github.datagenplorix.commonbase.system.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.app.Phase2IntegrationTest;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.rbac.RbacService;
import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;

@Phase2IntegrationTest
@Transactional
class UserServiceAdminGuardTest {

    @Autowired
    private UserService userService;

    @Autowired
    private SysUserRepository userRepository;

    @Autowired
    private SysRoleRepository roleRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void lastEnabledAdminCannotBeDisabled() {
        SysUser lastAdmin = createOnlyEnabledAdmin();

        assertThatThrownBy(() -> userService.update(
                lastAdmin.getId(), new UpdateUserRequest("Last Admin", false), otherAdmin()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("last enabled ADMIN");

        SysUser reloaded = userRepository.findById(lastAdmin.getId()).orElseThrow();
        assertThat(reloaded.isEnabled()).isTrue();
        assertThat(userRepository.countEnabledAdmins()).isEqualTo(1L);
    }

    @Test
    void lastEnabledAdminCannotLoseAdminRole() {
        SysUser lastAdmin = createOnlyEnabledAdmin();

        assertThatThrownBy(() -> userService.assignRoles(
                lastAdmin.getId(), new AssignRolesRequest(List.of()), otherAdmin()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("last enabled ADMIN");

        SysUser reloaded = userRepository.findById(lastAdmin.getId()).orElseThrow();
        assertThat(reloaded.getRoles()).extracting(SysRole::getCode).contains(RbacService.ADMIN_ROLE_CODE);
        assertThat(userRepository.countEnabledAdmins()).isEqualTo(1L);
    }

    @Test
    void nonLastEnabledAdminCanBeDisabled() {
        SysUser lastAdmin = createOnlyEnabledAdmin();
        SysRole adminRole = roleRepository.findByCode(RbacService.ADMIN_ROLE_CODE).orElseThrow();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        SysUser secondAdmin = new SysUser(
                "second-admin-" + suffix, passwordEncoder.encode("pw"), "Second Admin", true);
        secondAdmin.setRoles(new LinkedHashSet<>(List.of(adminRole)));
        userRepository.saveAndFlush(secondAdmin);
        assertThat(userRepository.countEnabledAdmins()).isEqualTo(2L);

        UserView updated = userService.update(
                lastAdmin.getId(), new UpdateUserRequest("Last Admin", false), otherAdmin());

        assertThat(updated.enabled()).isFalse();
        assertThat(userRepository.countEnabledAdmins()).isEqualTo(1L);
    }

    private SysUser createOnlyEnabledAdmin() {
        for (SysUser user : userRepository.findAll()) {
            if (user.getRoles().stream()
                    .anyMatch(role -> RbacService.ADMIN_ROLE_CODE.equals(role.getCode()))) {
                user.setEnabled(false);
                userRepository.save(user);
            }
        }
        userRepository.flush();
        SysRole adminRole = roleRepository.findByCode(RbacService.ADMIN_ROLE_CODE).orElseThrow();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        SysUser admin = new SysUser("last-admin-" + suffix, passwordEncoder.encode("pw"), "Last Admin", true);
        admin.setRoles(new LinkedHashSet<>(List.of(adminRole)));
        admin = userRepository.saveAndFlush(admin);
        assertThat(userRepository.countEnabledAdmins()).isEqualTo(1L);
        return admin;
    }

    private static AuditContext otherAdmin() {
        return AuditContext.of("some-other-operator", true);
    }
}
