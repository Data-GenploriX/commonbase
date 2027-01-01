package io.github.datagenplorix.commonbase.system.rbac;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.app.Phase2IntegrationTest;
import io.github.datagenplorix.commonbase.system.resource.SysResource;
import io.github.datagenplorix.commonbase.system.resource.SysResourceRepository;
import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;
import io.github.datagenplorix.commonbase.system.user.SysUser;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

@Phase2IntegrationTest
@Transactional
class RbacServiceTest {

    @Autowired
    private RbacService rbacService;

    @Autowired
    private SysUserRepository userRepository;

    @Autowired
    private SysRoleRepository roleRepository;

    @Autowired
    private SysResourceRepository resourceRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void adminRoleGrantsAllEnabledResources() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        SysRole adminRole = roleRepository.findByCode("ADMIN").orElseThrow();
        SysUser admin = new SysUser("rbac-admin-" + suffix, passwordEncoder.encode("pw"), "RBAC Admin", true);
        admin.setRoles(new LinkedHashSet<>(List.of(adminRole)));
        admin = userRepository.saveAndFlush(admin);

        AccessSnapshot access = rbacService.loadAccess(admin.getUsername()).orElseThrow();

        assertThat(access.enabled()).isTrue();
        assertThat(access.roles()).extracting(RoleRef::code).contains("ADMIN");
        List<String> enabledCodes = resourceRepository.findAllByEnabledTrue().stream()
                .map(SysResource::getCode)
                .toList();
        assertThat(access.permissions()).containsAll(enabledCodes);
        assertThat(access.permissions()).contains("system:user:read", "system:policy:read", "menu:dashboard");

        List<MenuNode> menus = rbacService.loadMenuTree(access);
        assertThat(menus).extracting(MenuNode::code).contains("menu:dashboard", "menu:system");
    }

    @Test
    void permissionsComeFromEnabledRolesAndEnabledResources() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        SysResource userRead = resourceRepository.findByCode("system:user:read").orElseThrow();
        SysResource disabledResource = new SysResource(null, "test:disabled:" + suffix, "Disabled API", "API");
        disabledResource.setEnabled(false);
        disabledResource = resourceRepository.saveAndFlush(disabledResource);

        SysRole role = new SysRole("TEST_ROLE_" + suffix, "Test Role", true);
        role.setResources(new LinkedHashSet<>(List.of(userRead, disabledResource)));
        role = roleRepository.saveAndFlush(role);

        SysUser user = new SysUser("rbac-user-" + suffix, passwordEncoder.encode("pw"), "RBAC User", true);
        user.setRoles(new LinkedHashSet<>(List.of(role)));
        user = userRepository.saveAndFlush(user);

        AccessSnapshot access = rbacService.loadAccess(user.getUsername()).orElseThrow();
        assertThat(access.roles()).extracting(RoleRef::code).containsExactly(role.getCode());
        assertThat(access.permissions()).containsExactly("system:user:read");

        role.setEnabled(false);
        roleRepository.saveAndFlush(role);
        AccessSnapshot afterDisableRole = rbacService.loadAccess(user.getUsername()).orElseThrow();
        assertThat(afterDisableRole.roles()).isEmpty();
        assertThat(afterDisableRole.permissions()).isEmpty();

        user.setEnabled(false);
        userRepository.saveAndFlush(user);
        assertThat(rbacService.loadAccess(user.getUsername()).orElseThrow().enabled()).isFalse();
    }

    @Test
    void menuTreeContainsOnlyGrantedEnabledMenus() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        SysResource menuSystem = resourceRepository.findByCode("menu:system").orElseThrow();
        SysResource menuUsers = resourceRepository.findByCode("menu:system:users").orElseThrow();

        SysRole role = new SysRole("TEST_MENU_ROLE_" + suffix, "Menu Role", true);
        role.setResources(new LinkedHashSet<>(List.of(menuSystem, menuUsers)));
        role = roleRepository.saveAndFlush(role);

        SysUser user = new SysUser("rbac-menu-" + suffix, passwordEncoder.encode("pw"), "Menu User", true);
        user.setRoles(new LinkedHashSet<>(List.of(role)));
        user = userRepository.saveAndFlush(user);

        AccessSnapshot access = rbacService.loadAccess(user.getUsername()).orElseThrow();
        assertThat(access.permissions()).containsExactly("menu:system", "menu:system:users");

        List<MenuNode> menus = rbacService.loadMenuTree(access);
        assertThat(menus).extracting(MenuNode::code).containsExactly("menu:system");
        assertThat(menus.get(0).children()).extracting(MenuNode::code).containsExactly("menu:system:users");
        assertThat(menus).noneMatch(menu -> "menu:dashboard".equals(menu.code()));
    }
}
