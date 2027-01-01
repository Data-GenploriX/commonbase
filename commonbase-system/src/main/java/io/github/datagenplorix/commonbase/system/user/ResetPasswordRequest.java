package io.github.datagenplorix.commonbase.system.user;

import jakarta.validation.constraints.NotBlank;

public record ResetPasswordRequest(@NotBlank String password) {

    @Override
    public String toString() {
        return "ResetPasswordRequest[password=***]";
    }
}
