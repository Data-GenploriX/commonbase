package io.github.datagenplorix.commonbase.system.role;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateRoleRequest(
        @NotBlank @Size(max = 128) String name,
        Boolean enabled) {
}
