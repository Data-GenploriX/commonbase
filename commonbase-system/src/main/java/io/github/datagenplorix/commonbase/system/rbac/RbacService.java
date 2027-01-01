package io.github.datagenplorix.commonbase.system.rbac;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.resource.SysResource;
import io.github.datagenplorix.commonbase.system.resource.SysResourceRepository;
import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.user.SysUser;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

/**
 * Computes effective roles, permissions and menus from the RBAC tables.
 *
 * <p>The ADMIN role is special-cased in code: it always grants every enabled
 * resource without requiring explicit {@code sys_role_resource} rows.</p>
 */
@Service
public class RbacService {

    public static final String ADMIN_ROLE_CODE = "ADMIN";
    private static final String RESOURCE_TYPE_MENU = "MENU";

    private final SysUserRepository userRepository;
    private final SysResourceRepository resourceRepository;

    public RbacService(SysUserRepository userRepository, SysResourceRepository resourceRepository) {
        this.userRepository = userRepository;
        this.resourceRepository = resourceRepository;
    }

    @Transactional(readOnly = true)
    public Optional<AccessSnapshot> loadAccess(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        return userRepository.findByUsername(username.trim()).map(this::toSnapshot);
    }

    @Transactional(readOnly = true)
    public List<MenuNode> loadMenuTree(AccessSnapshot access) {
        Set<String> granted = new HashSet<>(access.permissions());
        List<SysResource> menus = resourceRepository
                .findByTypeAndEnabledTrueOrderBySortOrderAscIdAsc(RESOURCE_TYPE_MENU)
                .stream()
                .filter(resource -> granted.contains(resource.getCode()))
                .toList();
        Map<Long, TreeNode> nodes = new LinkedHashMap<>();
        for (SysResource menu : menus) {
            nodes.put(menu.getId(), new TreeNode(menu));
        }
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
        return roots.stream().map(TreeNode::toNode).toList();
    }

    private AccessSnapshot toSnapshot(SysUser user) {
        List<SysRole> enabledRoles = user.getRoles().stream()
                .filter(SysRole::isEnabled)
                .sorted(Comparator.comparing(SysRole::getId))
                .toList();
        boolean admin = enabledRoles.stream().anyMatch(role -> ADMIN_ROLE_CODE.equals(role.getCode()));

        Set<String> permissionCodes = new TreeSet<>();
        if (admin) {
            resourceRepository.findAllByEnabledTrue().forEach(resource -> permissionCodes.add(resource.getCode()));
        } else {
            for (SysRole role : enabledRoles) {
                for (SysResource resource : role.getResources()) {
                    if (resource.isEnabled()) {
                        permissionCodes.add(resource.getCode());
                    }
                }
            }
        }
        List<RoleRef> roles = enabledRoles.stream()
                .map(role -> new RoleRef(role.getId(), role.getCode(), role.getName()))
                .toList();
        return new AccessSnapshot(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.isEnabled(),
                roles,
                List.copyOf(permissionCodes));
    }

    private static final class TreeNode {

        private final SysResource resource;
        private final List<TreeNode> children = new ArrayList<>();

        private TreeNode(SysResource resource) {
            this.resource = resource;
        }

        private MenuNode toNode() {
            return new MenuNode(
                    resource.getId(),
                    resource.getParentId(),
                    resource.getCode(),
                    resource.getName(),
                    resource.getType(),
                    resource.getPath(),
                    resource.getSortOrder(),
                    children.stream().map(TreeNode::toNode).toList());
        }
    }
}
