package io.github.datagenplorix.commonbase.system.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PasswordPolicyTest {

    @Test
    void acceptsStrongPassword() {
        assertThatCode(() -> PasswordPolicy.validate("correct-horse-1", "alice", "password"))
                .doesNotThrowAnyException();
        assertThatCode(() -> PasswordPolicy.validate("passw0rd-123", "alice", "password"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsBlankShortAndTooLongPasswords() {
        assertThatThrownBy(() -> PasswordPolicy.validate(null, "alice", "password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
        assertThatThrownBy(() -> PasswordPolicy.validate("   ", "alice", "password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
        assertThatThrownBy(() -> PasswordPolicy.validate("short-pass1", "alice", "password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 12 characters");
        assertThatThrownBy(() -> PasswordPolicy.validate("é".repeat(40), "alice", "password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at most 72 UTF-8 bytes");
    }

    @Test
    void rejectsUsernameAndCommonPasswords() {
        assertThatThrownBy(() -> PasswordPolicy.validate("administrator", "administrator", "password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be the same as the username");
        assertThatThrownBy(() -> PasswordPolicy.validate("password1234", "alice", "password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too common");
    }

    @Test
    void errorMessageNeverEchoesTheSubmittedPassword() {
        // Must actually violate the policy (shorter than 12 characters) so the
        // assertion below exercises the error message path.
        String password = "short-pass1";
        assertThatThrownBy(() -> PasswordPolicy.validate(password, "alice", "password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 12 characters")
                .hasMessageNotContaining(password);
    }
}
