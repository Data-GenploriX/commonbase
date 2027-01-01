package io.github.datagenplorix.commonbase.system.security;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;
import io.github.datagenplorix.commonbase.system.user.SysUser;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

/**
 * First-run initialization only: when {@code sys_user} is empty, create the
 * initial administrator from {@code commonbase.security.bootstrap.*} and assign
 * the configured roles. As soon as any user exists, configuration is never
 * used for authentication again and nothing is overwritten.
 */
@Component
public class BootstrapAdminInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminInitializer.class);
    private static final int USERNAME_MAX_LENGTH = 64;
    private static final int DISPLAY_NAME_MAX_LENGTH = 128;

    private final SecurityProperties properties;
    private final SysUserRepository userRepository;
    private final SysRoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public BootstrapAdminInitializer(
            SecurityProperties properties,
            SysUserRepository userRepository,
            SysRoleRepository roleRepository,
            PasswordEncoder passwordEncoder,
            AuditService auditService) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        initialize();
    }

    /**
     * Creates the first administrator if, and only if, no user exists yet.
     * Exposed for tests that exercise the first-run path.
     */
    @Transactional
    public void initialize() {
        if (userRepository.count() > 0) {
            return;
        }
        SecurityProperties.Bootstrap bootstrap = properties.bootstrap();
        String username = requireText(bootstrap.username(), "commonbase.security.bootstrap.username");
        String password = requireText(bootstrap.password(), "commonbase.security.bootstrap.password");
        String configuredDisplayName = bootstrap.displayName();
        String displayName = configuredDisplayName == null || configuredDisplayName.isBlank()
                ? username
                : configuredDisplayName.trim();
        validateUsername(username);
        validateDisplayName(displayName);
        validatePassword(password, username);
        List<String> roleCodes = resolveRoles(bootstrap.roles());

        Set<SysRole> roles = new LinkedHashSet<>();
        for (String roleCode : roleCodes) {
            roles.add(findOrCreateRole(roleCode));
        }
        SysUser admin = new SysUser(username, passwordEncoder.encode(password), displayName, true);
        admin.setRoles(roles);
        userRepository.saveAndFlush(admin);
        auditService.record(new AuditEvent(
                "bootstrap",
                "BOOTSTRAP_ADMIN_CREATE",
                "user",
                String.valueOf(admin.getId()),
                AuditResult.SUCCESS,
                null,
                null,
                "username=" + admin.getUsername() + " roles=" + roleCodes));
        log.info("Initialized first administrator '{}' with roles {}", username, roleCodes);
    }

    private SysRole findOrCreateRole(String code) {
        return roleRepository.findByCode(code)
                .orElseGet(() -> roleRepository.saveAndFlush(new SysRole(code, code, true)));
    }

    private static String requireText(String value, String propertyName) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(propertyName + " must be configured");
        }
        return value.trim();
    }

    private static void validateUsername(String username) {
        if (username.length() > USERNAME_MAX_LENGTH) {
            throw new IllegalStateException(
                    "commonbase.security.bootstrap.username must be at most " + USERNAME_MAX_LENGTH + " characters");
        }
        for (char character : username.toCharArray()) {
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                throw new IllegalStateException(
                        "commonbase.security.bootstrap.username must not contain whitespace or control characters");
            }
        }
    }

    private static void validateDisplayName(String displayName) {
        if (displayName.length() > DISPLAY_NAME_MAX_LENGTH) {
            throw new IllegalStateException("commonbase.security.bootstrap.display-name must be at most "
                    + DISPLAY_NAME_MAX_LENGTH + " characters");
        }
    }

    private static void validatePassword(String password, String username) {
        try {
            PasswordPolicy.validate(password, username, "commonbase.security.bootstrap.password");
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(
                    exception.getMessage()
                            + "; set COMMONBASE_SECURITY_BOOTSTRAP_PASSWORD to a stronger password",
                    exception);
        }
    }

    private static List<String> resolveRoles(List<String> roles) {
        try {
            return BootstrapRoles.requireAdmin(roles);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(exception.getMessage(), exception);
        }
    }
}
