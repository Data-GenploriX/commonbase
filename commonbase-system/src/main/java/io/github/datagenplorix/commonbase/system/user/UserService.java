package io.github.datagenplorix.commonbase.system.user;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.rbac.RbacService;
import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.ForbiddenException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;
import io.github.datagenplorix.commonbase.system.security.PasswordPolicy;

/**
 * User management against {@code sys_user}. There is no delete operation in
 * Phase 2; users are disabled through {@code enabled=false}.
 */
@Service
public class UserService {

    private static final int USERNAME_MAX_LENGTH = 64;
    private static final int DISPLAY_NAME_MAX_LENGTH = 128;
    private final SysUserRepository userRepository;
    private final SysRoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public UserService(
            SysUserRepository userRepository,
            SysRoleRepository roleRepository,
            PasswordEncoder passwordEncoder,
            AuditService auditService) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public PageResult<UserView> list(String keyword, int page, int size) {
        PageResult.requireValidPage(page, size);
        String trimmed = keyword == null ? "" : keyword.trim();
        Specification<SysUser> specification = (root, query, builder) -> {
            if (trimmed.isEmpty()) {
                return builder.conjunction();
            }
            String pattern = "%" + escapeLike(trimmed.toLowerCase(Locale.ROOT)) + "%";
            List<Predicate> matches = List.of(
                    builder.like(builder.lower(root.get("username")), pattern, '\\'),
                    builder.like(builder.lower(root.get("displayName")), pattern, '\\'));
            return builder.or(matches.toArray(Predicate[]::new));
        };
        Page<SysUser> result = userRepository.findAll(
                specification,
                PageRequest.of(page - 1, size, Sort.by(Sort.Order.asc("id"))));
        List<UserView> items = result.getContent().stream().map(this::toView).toList();
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    @Transactional
    public UserView create(CreateUserRequest request, AuditContext context) {
        lockAdminMutations();
        String username = normalizeUsername(request.username());
        String displayName = normalizeDisplayName(request.displayName());
        String password = validatePassword(request.password(), username);
        if (userRepository.existsByUsername(username)) {
            throw new ConflictException("username already exists: " + username);
        }
        Set<SysRole> roles = resolveRoles(request.roleIds());
        requireAdminToGrantAdminRole(roles, context);
        boolean enabled = request.enabled() == null || request.enabled();
        SysUser user = new SysUser(username, passwordEncoder.encode(password), displayName, enabled);
        user.setRoles(roles);
        SysUser saved = userRepository.saveAndFlush(user);
        List<Long> roleIds = saved.getRoles().stream().map(SysRole::getId).sorted().toList();
        auditService.record(context.success(
                "USER_CREATE",
                "user",
                String.valueOf(saved.getId()),
                "username=" + saved.getUsername() + " roleIds=" + roleIds));
        return toView(saved);
    }

    @Transactional
    public UserView update(long id, UpdateUserRequest request, AuditContext context) {
        lockAdminMutations();
        SysUser user = find(id);
        boolean targetHoldsAdminRole = holdsAdminRole(user);
        if (targetHoldsAdminRole && !context.admin()) {
            throw new ForbiddenException("only ADMIN can modify a user holding the ADMIN role");
        }
        boolean disabling = request.enabled() != null && !request.enabled();
        if (disabling) {
            if (user.getUsername().equals(context.actor())) {
                throw new BadRequestException("you cannot disable your own account");
            }
            if (user.isEnabled() && targetHoldsAdminRole && userRepository.countEnabledAdmins() <= 1) {
                throw new BadRequestException("cannot disable the last enabled ADMIN user");
            }
        }
        user.setDisplayName(normalizeDisplayName(request.displayName()));
        if (request.enabled() != null) {
            user.setEnabled(request.enabled());
        }
        user.setUpdatedAt(Instant.now());
        SysUser saved = userRepository.saveAndFlush(user);
        auditService.record(context.success(
                "USER_UPDATE",
                "user",
                String.valueOf(saved.getId()),
                "username=" + saved.getUsername() + " enabled=" + saved.isEnabled()));
        return toView(saved);
    }

    @Transactional
    public UserView assignRoles(long id, AssignRolesRequest request, AuditContext context) {
        lockAdminMutations();
        SysUser user = find(id);
        if (!context.admin()) {
            throw new ForbiddenException("only ADMIN can assign or revoke user roles");
        }
        Set<SysRole> roles = resolveRoles(request.roleIds());
        boolean currentlyAdmin = holdsAdminRole(user);
        boolean willStayAdmin = roles.stream().anyMatch(role -> RbacService.ADMIN_ROLE_CODE.equals(role.getCode()));
        if (currentlyAdmin && !willStayAdmin) {
            if (user.getUsername().equals(context.actor())) {
                throw new BadRequestException("you cannot remove the ADMIN role from yourself");
            }
            if (user.isEnabled() && userRepository.countEnabledAdmins() <= 1) {
                throw new BadRequestException("cannot remove the ADMIN role from the last enabled ADMIN user");
            }
        }
        user.getRoles().clear();
        user.getRoles().addAll(roles);
        user.setUpdatedAt(Instant.now());
        SysUser saved = userRepository.saveAndFlush(user);
        List<Long> roleIds = saved.getRoles().stream().map(SysRole::getId).sorted().toList();
        auditService.record(context.success(
                "USER_ASSIGN_ROLE",
                "user",
                String.valueOf(saved.getId()),
                "username=" + saved.getUsername() + " roleIds=" + roleIds));
        return toView(saved);
    }

    @Transactional
    public void resetPassword(long id, ResetPasswordRequest request, AuditContext context) {
        SysUser user = find(id);
        if (holdsAdminRole(user) && !context.admin()) {
            throw new ForbiddenException("only ADMIN can reset the password of a user holding the ADMIN role");
        }
        user.setPasswordHash(passwordEncoder.encode(validatePassword(request.password(), user.getUsername())));
        user.setUpdatedAt(Instant.now());
        userRepository.saveAndFlush(user);
        auditService.record(context.success(
                "USER_RESET_PASSWORD",
                "user",
                String.valueOf(user.getId()),
                "username=" + user.getUsername()));
    }

    private SysUser find(long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("user not found: " + id));
    }

    /**
     * Serializes all admin-set-changing user writes on the ADMIN role row.
     * Must be called before loading the target user so the last-enabled-ADMIN
     * count and the write it guards observe the same committed state.
     */
    private void lockAdminMutations() {
        roleRepository.findByCodeForUpdate(RbacService.ADMIN_ROLE_CODE);
    }

    private static boolean holdsAdminRole(SysUser user) {
        return user.getRoles().stream()
                .anyMatch(role -> RbacService.ADMIN_ROLE_CODE.equals(role.getCode()));
    }

    private static void requireAdminToGrantAdminRole(Set<SysRole> roles, AuditContext context) {
        boolean grantsAdmin = roles.stream()
                .anyMatch(role -> RbacService.ADMIN_ROLE_CODE.equals(role.getCode()));
        if (grantsAdmin && !context.admin()) {
            throw new ForbiddenException("only ADMIN can assign the ADMIN role");
        }
    }

    private Set<SysRole> resolveRoles(List<Long> roleIds) {
        Set<SysRole> roles = new LinkedHashSet<>();
        if (roleIds == null || roleIds.isEmpty()) {
            return roles;
        }
        if (roleIds.stream().anyMatch(Objects::isNull)) {
            throw new BadRequestException("roleIds must not contain null");
        }
        List<Long> distinctIds = roleIds.stream().distinct().toList();
        List<SysRole> found = roleRepository.findAllById(distinctIds);
        if (found.size() != distinctIds.size()) {
            Set<Long> foundIds = found.stream().map(SysRole::getId).collect(Collectors.toSet());
            List<Long> missing = distinctIds.stream().filter(roleId -> !foundIds.contains(roleId)).toList();
            throw new BadRequestException("unknown roleIds: " + missing);
        }
        found.stream().sorted(Comparator.comparing(SysRole::getId)).forEach(roles::add);
        return roles;
    }

    private UserView toView(SysUser user) {
        List<UserView.RoleSummary> roles = user.getRoles().stream()
                .sorted(Comparator.comparing(SysRole::getId))
                .map(role -> new UserView.RoleSummary(role.getId(), role.getCode(), role.getName()))
                .toList();
        return new UserView(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.isEnabled(),
                roles,
                user.getCreatedAt(),
                user.getUpdatedAt());
    }

    private static String normalizeUsername(String raw) {
        String username = raw == null ? "" : raw.trim();
        if (username.isEmpty()) {
            throw new BadRequestException("username must not be blank");
        }
        if (username.length() > USERNAME_MAX_LENGTH) {
            throw new BadRequestException("username must be at most " + USERNAME_MAX_LENGTH + " characters");
        }
        for (char character : username.toCharArray()) {
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                throw new BadRequestException("username must not contain whitespace or control characters");
            }
        }
        return username;
    }

    private static String normalizeDisplayName(String raw) {
        String displayName = raw == null ? "" : raw.trim();
        if (displayName.isEmpty()) {
            throw new BadRequestException("displayName must not be blank");
        }
        if (displayName.length() > DISPLAY_NAME_MAX_LENGTH) {
            throw new BadRequestException("displayName must be at most " + DISPLAY_NAME_MAX_LENGTH + " characters");
        }
        return displayName;
    }

    private static String validatePassword(String raw, String username) {
        try {
            PasswordPolicy.validate(raw, username, "password");
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(exception.getMessage());
        }
        return raw;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
