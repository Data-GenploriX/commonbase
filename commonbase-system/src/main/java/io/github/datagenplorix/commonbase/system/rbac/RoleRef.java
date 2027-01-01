package io.github.datagenplorix.commonbase.system.rbac;

/**
 * Minimal role projection used in access snapshots.
 */
public record RoleRef(long id, String code, String name) {
}
