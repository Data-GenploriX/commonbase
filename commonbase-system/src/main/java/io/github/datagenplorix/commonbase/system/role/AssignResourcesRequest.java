package io.github.datagenplorix.commonbase.system.role;

import java.util.List;

import jakarta.validation.constraints.NotNull;

public record AssignResourcesRequest(@NotNull List<Long> resourceIds) {
}
