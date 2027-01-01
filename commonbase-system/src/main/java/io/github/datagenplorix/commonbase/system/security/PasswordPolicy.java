package io.github.datagenplorix.commonbase.system.security;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * Minimum password requirements for credentials managed by commonbase.
 *
 * <p>The policy intentionally uses length and simple deny-lists rather than
 * character-composition rules (NIST-style guidance): passwords must be at
 * least {@value #MIN_LENGTH} characters, at most {@value #MAX_UTF8_BYTES} UTF-8
 * bytes (the BCrypt input limit), must not equal the account username and must
 * not be one of a small list of common passwords. Error messages never echo
 * the submitted password.</p>
 */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_UTF8_BYTES = 72;

    private static final Set<String> COMMON_WEAK_PASSWORDS = Set.of(
            "password1234",
            "passwordpassword",
            "123456789012",
            "qwerty123456",
            "admin1234567",
            "changeme1234",
            "welcome12345",
            "letmein12345",
            "commonbase123");

    private PasswordPolicy() {
    }

    /**
     * Validates a password for the given account username.
     *
     * @param password  raw password (never trimmed or otherwise modified)
     * @param username  account username; may be {@code null} when not known yet
     * @param fieldName name used in error messages, e.g. {@code password} or
     *                  {@code commonbase.security.bootstrap.password}
     * @throws IllegalArgumentException when the password violates the policy
     */
    public static void validate(String password, String username, String fieldName) {
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        if (password.length() < MIN_LENGTH) {
            throw new IllegalArgumentException(
                    fieldName + " must be at least " + MIN_LENGTH + " characters");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_UTF8_BYTES) {
            throw new IllegalArgumentException(
                    fieldName + " must be at most " + MAX_UTF8_BYTES + " UTF-8 bytes");
        }
        String comparable = password.trim().toLowerCase(Locale.ROOT);
        if (username != null && !username.isBlank()
                && comparable.equals(username.trim().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException(fieldName + " must not be the same as the username");
        }
        if (COMMON_WEAK_PASSWORDS.contains(comparable)) {
            throw new IllegalArgumentException(fieldName + " is too common; choose a stronger password");
        }
    }
}
