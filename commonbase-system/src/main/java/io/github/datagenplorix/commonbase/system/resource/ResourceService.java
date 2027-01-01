package io.github.datagenplorix.commonbase.system.resource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.RoleAuthorityNamespace;

/**
 * Menu, button and API resource catalog management.
 */
@Service
public class ResourceService {

    private static final int CODE_MAX_LENGTH = 128;
    private static final int NAME_MAX_LENGTH = 128;
    private static final String RESOURCE_TREE_LOCK_SQL =
            "SELECT pg_advisory_xact_lock(hashtextextended('commonbase.sys_resource_tree', 0))";

    private final SysResourceRepository resourceRepository;
    private final AuditService auditService;
    private final JdbcTemplate jdbcTemplate;

    public ResourceService(
            SysResourceRepository resourceRepository, AuditService auditService, JdbcTemplate jdbcTemplate) {
        this.resourceRepository = resourceRepository;
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public List<ResourceView> tree() {
        Map<Long, TreeNode> nodes = index(resourceRepository.findAllByOrderBySortOrderAscIdAsc());
        return roots(nodes).stream().map(TreeNode::toView).toList();
    }

    @Transactional
    public ResourceView create(ResourceRequest request, AuditContext context) {
        lockResourceTree();
        String code = normalizeCode(request.code());
        String name = normalizeName(request.name());
        ResourceType type = ResourceType.parse(request.type());
        String path = normalizeOptionalText(request.path(), 256, "path");
        String method = normalizeOptionalText(request.method(), 16, "method");
        if (resourceRepository.existsByCode(code)) {
            throw new ConflictException("resource code already exists: " + code);
        }
        Long parentId = request.parentId();
        if (parentId != null && !resourceRepository.existsById(parentId)) {
            throw new NotFoundException("parent resource not found: " + parentId);
        }
        SysResource resource = new SysResource(parentId, code, name, type.name());
        resource.setPath(path);
        resource.setMethod(method);
        resource.setSortOrder(request.sortOrder() == null ? 0 : request.sortOrder());
        resource.setEnabled(request.enabled() == null || request.enabled());
        SysResource saved = resourceRepository.saveAndFlush(resource);
        auditService.record(context.success(
                "RESOURCE_CREATE", "resource", String.valueOf(saved.getId()), "code=" + saved.getCode()));
        return toBasicView(saved);
    }

    @Transactional
    public ResourceView update(long id, ResourceRequest request, AuditContext context) {
        lockResourceTree();
        SysResource resource = find(id);
        String code = normalizeCode(request.code());
        String name = normalizeName(request.name());
        ResourceType type = ResourceType.parse(request.type());
        String path = normalizeOptionalText(request.path(), 256, "path");
        String method = normalizeOptionalText(request.method(), 16, "method");
        if (!code.equals(resource.getCode()) && resourceRepository.existsByCode(code)) {
            throw new ConflictException("resource code already exists: " + code);
        }
        Long parentId = request.parentId();
        validateParent(id, parentId);
        resource.setParentId(parentId);
        resource.setCode(code);
        resource.setName(name);
        resource.setType(type.name());
        resource.setPath(path);
        resource.setMethod(method);
        if (request.sortOrder() != null) {
            resource.setSortOrder(request.sortOrder());
        }
        if (request.enabled() != null) {
            resource.setEnabled(request.enabled());
        }
        resource.setUpdatedAt(Instant.now());
        SysResource saved = resourceRepository.saveAndFlush(resource);
        auditService.record(context.success(
                "RESOURCE_UPDATE", "resource", String.valueOf(saved.getId()), "code=" + saved.getCode()));
        return findView(saved);
    }

    @Transactional
    public void delete(long id, AuditContext context) {
        lockResourceTree();
        SysResource resource = find(id);
        if (resourceRepository.existsByParentId(id)) {
            throw new ConflictException("resource has child resources and cannot be deleted: " + id);
        }
        String code = resource.getCode();
        resourceRepository.delete(resource);
        resourceRepository.flush();
        auditService.record(context.success(
                "RESOURCE_DELETE", "resource", String.valueOf(id), "code=" + code));
    }

    private SysResource find(long id) {
        return resourceRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("resource not found: " + id));
    }

    /**
     * Serializes resource-tree structure changes across transactions. The lock
     * is acquired before reading any node so the ancestor walk in
     * {@link #validateParent(long, Long)} cannot race with a concurrent parent
     * change and commit a cycle (for example A.parent=B and B.parent=A).
     */
    private void lockResourceTree() {
        jdbcTemplate.execute(RESOURCE_TREE_LOCK_SQL);
    }

    private void validateParent(long id, Long parentId) {
        if (parentId == null) {
            return;
        }
        if (parentId.equals(id)) {
            throw new BadRequestException("resource cannot be its own parent");
        }
        if (!resourceRepository.existsById(parentId)) {
            throw new NotFoundException("parent resource not found: " + parentId);
        }
        Set<Long> visited = new HashSet<>();
        Long cursor = parentId;
        while (cursor != null) {
            if (cursor.equals(id)) {
                throw new BadRequestException("resource parent would create a cycle");
            }
            if (!visited.add(cursor)) {
                throw new BadRequestException("resource parent would create a cycle");
            }
            SysResource parent = resourceRepository.findById(cursor).orElse(null);
            if (parent == null) {
                throw new NotFoundException("parent resource not found: " + cursor);
            }
            cursor = parent.getParentId();
        }
    }

    private ResourceView findView(SysResource resource) {
        Map<Long, TreeNode> nodes = index(resourceRepository.findAllByOrderBySortOrderAscIdAsc());
        roots(nodes);
        TreeNode node = nodes.get(resource.getId());
        return node == null ? toBasicView(resource) : node.toView();
    }

    private static ResourceView toBasicView(SysResource resource) {
        return new ResourceView(
                resource.getId(),
                resource.getParentId(),
                resource.getCode(),
                resource.getName(),
                resource.getType(),
                resource.getPath(),
                resource.getMethod(),
                resource.getSortOrder(),
                resource.isEnabled(),
                List.of());
    }

    private static Map<Long, TreeNode> index(List<SysResource> resources) {
        Map<Long, TreeNode> nodes = new LinkedHashMap<>();
        for (SysResource resource : resources) {
            nodes.put(resource.getId(), new TreeNode(resource));
        }
        return nodes;
    }

    private static List<TreeNode> roots(Map<Long, TreeNode> nodes) {
        List<TreeNode> roots = new ArrayList<>();
        for (TreeNode node : nodes.values()) {
            Long parentId = node.resource.getParentId();
            TreeNode parent = parentId == null ? null : nodes.get(parentId);
            if (parent == null) {
                roots.add(node);
            } else {
                parent.children.add(node);
            }
        }
        return roots;
    }

    private static String normalizeCode(String raw) {
        String code = raw == null ? "" : raw.trim();
        if (code.isEmpty()) {
            throw new BadRequestException("resource code must not be blank");
        }
        if (code.length() > CODE_MAX_LENGTH) {
            throw new BadRequestException("resource code must be at most " + CODE_MAX_LENGTH + " characters");
        }
        for (char character : code.toCharArray()) {
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                throw new BadRequestException("resource code must not contain whitespace or control characters");
            }
        }
        if (RoleAuthorityNamespace.isReservedPermissionCode(code)) {
            // Resource codes become permission authorities; ROLE_* is reserved
            // for role authorities such as ROLE_ADMIN and must never be mintable.
            throw new BadRequestException(
                    "resource code must not start with the reserved ROLE_ prefix (case-insensitive): " + code);
        }
        return code;
    }

    private static String normalizeName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new BadRequestException("resource name must not be blank");
        }
        if (name.length() > NAME_MAX_LENGTH) {
            throw new BadRequestException("resource name must be at most " + NAME_MAX_LENGTH + " characters");
        }
        return name;
    }

    private static String normalizeOptionalText(String raw, int maxLength, String field) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return value;
    }

    private static final class TreeNode {

        private final SysResource resource;
        private final List<TreeNode> children = new ArrayList<>();

        private TreeNode(SysResource resource) {
            this.resource = resource;
        }

        private ResourceView toView() {
            return new ResourceView(
                    resource.getId(),
                    resource.getParentId(),
                    resource.getCode(),
                    resource.getName(),
                    resource.getType(),
                    resource.getPath(),
                    resource.getMethod(),
                    resource.getSortOrder(),
                    resource.isEnabled(),
                    children.stream().map(TreeNode::toView).toList());
        }
    }
}
