package io.github.datagenplorix.commonbase.system.role;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.rbac.RbacService;
import io.github.datagenplorix.commonbase.system.resource.SysResource;
import io.github.datagenplorix.commonbase.system.resource.SysResourceRepository;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.ForbiddenException;
import io.github.datagenplorix.commonbase.system.security.ListResult;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Role management against {@code sys_role} and {@code sys_role_resource}.
 * Roles are never deleted in Phase 2; they are disabled through
 * {@code enabled=false}.
 */
@Service
public class RoleService {

    private static final int CODE_MAX_LENGTH = 64;
    private static final int NAME_MAX_LENGTH = 128;

    private final SysRoleRepository roleRepository;
    private final SysResourceRepository resourceRepository;
    private final AuditService auditService;

    public RoleService(
            SysRoleRepository roleRepository,
            SysResourceRepository resourceRepository,
            AuditService auditService) {
        this.roleRepository = roleRepository;
        this.resourceRepository = resourceRepository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public ListResult<RoleView> list() {
        List<RoleView> items = roleRepository.findAllByOrderByIdAsc().stream().map(this::toView).toList();
        return new ListResult<>(items, items.size());
    }

    @Transactional
    public RoleView create(CreateRoleRequest request, AuditContext context) {
        String code = normalizeCode(request.code());
        String name = normalizeName(request.name());
        if (RbacService.ADMIN_ROLE_CODE.equals(code) && !context.admin()) {
            throw new ForbiddenException("only ADMIN can create the ADMIN role");
        }
        if (roleRepository.existsByCode(code)) {
            throw new ConflictException("role code already exists: " + code);
        }
        boolean enabled = request.enabled() == null || request.enabled();
        SysRole saved = roleRepository.saveAndFlush(new SysRole(code, name, enabled));
        auditService.record(context.success(
                "ROLE_CREATE", "role", String.valueOf(saved.getId()), "code=" + saved.getCode()));
        return toView(saved);
    }

    @Transactional
    public RoleView update(long id, UpdateRoleRequest request, AuditContext context) {
        SysRole role = find(id);
        if (isAdminRole(role)) {
            if (!context.admin()) {
                throw new ForbiddenException("only ADMIN can modify the ADMIN role");
            }
            if (request.enabled() != null && !request.enabled()) {
                throw new BadRequestException("the ADMIN role cannot be disabled");
            }
        }
        role.setName(normalizeName(request.name()));
        if (request.enabled() != null) {
            role.setEnabled(request.enabled());
        }
        role.setUpdatedAt(Instant.now());
        SysRole saved = roleRepository.saveAndFlush(role);
        auditService.record(context.success(
                "ROLE_UPDATE",
                "role",
                String.valueOf(saved.getId()),
                "code=" + saved.getCode() + " enabled=" + saved.isEnabled()));
        return toView(saved);
    }

    @Transactional
    public RoleView assignResources(long id, AssignResourcesRequest request, AuditContext context) {
        SysRole role = find(id);
        if (!context.admin()) {
            throw new ForbiddenException("only ADMIN can assign resources to roles");
        }
        if (isAdminRole(role)) {
            throw new BadRequestException(
                    "the ADMIN role implicitly owns all enabled resources; explicit resource assignment is not allowed");
        }
        Set<SysResource> resources = resolveResources(request.resourceIds());
        role.getResources().clear();
        role.getResources().addAll(resources);
        role.setUpdatedAt(Instant.now());
        SysRole saved = roleRepository.saveAndFlush(role);
        List<Long> resourceIds = saved.getResources().stream().map(SysResource::getId).sorted().toList();
        auditService.record(context.success(
                "ROLE_ASSIGN_RESOURCE",
                "role",
                String.valueOf(saved.getId()),
                "code=" + saved.getCode() + " resourceIds=" + resourceIds));
        return toView(saved);
    }

    private SysRole find(long id) {
        return roleRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("role not found: " + id));
    }

    private Set<SysResource> resolveResources(List<Long> resourceIds) {
        Set<SysResource> resources = new LinkedHashSet<>();
        if (resourceIds == null || resourceIds.isEmpty()) {
            return resources;
        }
        if (resourceIds.stream().anyMatch(Objects::isNull)) {
            throw new BadRequestException("resourceIds must not contain null");
        }
        List<Long> distinctIds = resourceIds.stream().distinct().toList();
        List<SysResource> found = resourceRepository.findAllById(distinctIds);
        if (found.size() != distinctIds.size()) {
            Set<Long> foundIds = found.stream().map(SysResource::getId).collect(Collectors.toSet());
            List<Long> missing = distinctIds.stream().filter(resourceId -> !foundIds.contains(resourceId)).toList();
            throw new BadRequestException("unknown resourceIds: " + missing);
        }
        found.stream().sorted(Comparator.comparing(SysResource::getId)).forEach(resources::add);
        return resources;
    }

    private RoleView toView(SysRole role) {
        List<Long> resourceIds;
        if (isAdminRole(role)) {
            // ADMIN implicitly owns every enabled resource; report the same set
            // that authorization actually uses instead of only explicit rows.
            resourceIds = resourceRepository.findAllByEnabledTrue().stream()
                    .map(SysResource::getId)
                    .sorted()
                    .toList();
        } else {
            resourceIds = role.getResources().stream()
                    .map(SysResource::getId)
                    .sorted()
                    .toList();
        }
        return new RoleView(
                role.getId(),
                role.getCode(),
                role.getName(),
                role.isEnabled(),
                resourceIds,
                role.getCreatedAt(),
                role.getUpdatedAt());
    }

    private static boolean isAdminRole(SysRole role) {
        return RbacService.ADMIN_ROLE_CODE.equals(role.getCode());
    }

    private static String normalizeCode(String raw) {
        String code = raw == null ? "" : raw.trim();
        if (code.isEmpty()) {
            throw new BadRequestException("role code must not be blank");
        }
        if (code.length() > CODE_MAX_LENGTH) {
            throw new BadRequestException("role code must be at most " + CODE_MAX_LENGTH + " characters");
        }
        for (char character : code.toCharArray()) {
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                throw new BadRequestException("role code must not contain whitespace or control characters");
            }
        }
        return code;
    }

    private static String normalizeName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new BadRequestException("role name must not be blank");
        }
        if (name.length() > NAME_MAX_LENGTH) {
            throw new BadRequestException("role name must be at most " + NAME_MAX_LENGTH + " characters");
        }
        return name;
    }
}
