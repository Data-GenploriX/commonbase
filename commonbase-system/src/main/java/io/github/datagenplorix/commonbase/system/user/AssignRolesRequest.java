package io.github.datagenplorix.commonbase.system.user;

import java.util.List;

import jakarta.validation.constraints.NotNull;

public record AssignRolesRequest(@NotNull List<Long> roleIds) {
}
