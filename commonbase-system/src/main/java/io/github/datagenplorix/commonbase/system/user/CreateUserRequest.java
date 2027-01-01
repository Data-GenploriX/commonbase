package io.github.datagenplorix.commonbase.system.user;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateUserRequest(
        @NotBlank @Size(max = 64) String username,
        @NotBlank String password,
        @NotBlank @Size(max = 128) String displayName,
        Boolean enabled,
        List<Long> roleIds) {

    @Override
    public String toString() {
        return "CreateUserRequest[username=" + username + ", password=***, displayName=" + displayName
                + ", enabled=" + enabled + ", roleIds=" + roleIds + "]";
    }
}
