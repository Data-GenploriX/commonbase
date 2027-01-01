package io.github.datagenplorix.commonbase.system.resource;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ResourceRequest(
        Long parentId,
        @NotBlank @Size(max = 128) String code,
        @NotBlank @Size(max = 128) String name,
        @NotBlank String type,
        @Size(max = 256) String path,
        @Size(max = 16) String method,
        Integer sortOrder,
        Boolean enabled) {
}
