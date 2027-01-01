package io.github.datagenplorix.commonbase.system.security;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Normalization and validation of {@code commonbase.security.bootstrap.roles}.
 *
 * <p>Role codes may be supplied comma-separated, with or without the optional
 * {@code ROLE_} prefix, and {@code ADMIN} is matched case-insensitively and
 * canonicalized to {@link #ADMIN}. An empty/null configuration keeps the
 * historical default of {@code [ADMIN]}. The first-run administrator must
 * include the ADMIN role; otherwise bootstrap would create a user that is not
 * actually an administrator.</p>
 */
public final class BootstrapRoles {

    public static final String ADMIN = "ADMIN";
    public static final int MAX_CODE_LENGTH = 64;
    private static final String ROLE_PREFIX = "ROLE_";

    private BootstrapRoles() {
    }

    /**
     * Normalizes configured bootstrap role codes. Does not require ADMIN by
     * itself; {@link #requireAdmin(List)} adds the first-run administrator
     * guarantee.
     */
    public static List<String> normalize(List<String> roles) {
        Set<String> normalized = new LinkedHashSet<>();
        if (roles != null) {
            for (String raw : roles) {
                if (raw == null) {
                    continue;
                }
                for (String part : raw.split(",")) {
                    String code = part.trim();
                    if (code.isEmpty()) {
                        continue;
                    }
                    if (code.regionMatches(true, 0, ROLE_PREFIX, 0, ROLE_PREFIX.length())) {
                        code = code.substring(ROLE_PREFIX.length()).trim();
                        if (code.isEmpty()) {
                            continue;
                        }
                    }
                    if (ADMIN.equalsIgnoreCase(code)) {
                        code = ADMIN;
                    }
                    validateCode(code);
                    normalized.add(code);
                }
            }
        }
        return normalized.isEmpty() ? List.of(ADMIN) : List.copyOf(normalized);
    }

    /**
     * Normalizes the configured roles and requires ADMIN to be present.
     *
     * @throws IllegalArgumentException with an explicit configuration error
     *         when the normalized roles do not include ADMIN or contain an
     *         invalid role code
     */
    public static List<String> requireAdmin(List<String> roles) {
        List<String> normalized = normalize(roles);
        if (!normalized.contains(ADMIN)) {
            throw new IllegalArgumentException(
                    "commonbase.security.bootstrap.roles must include ADMIN "
                            + "(case-insensitive; optional ROLE_ prefix); configured roles: " + normalized);
        }
        return normalized;
    }

    private static void validateCode(String code) {
        if (code.length() > MAX_CODE_LENGTH) {
            throw new IllegalArgumentException(
                    "commonbase.security.bootstrap.roles contains a role code longer than "
                            + MAX_CODE_LENGTH + " characters");
        }
        for (char character : code.toCharArray()) {
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                throw new IllegalArgumentException(
                        "commonbase.security.bootstrap.roles contains a role code with whitespace or control characters");
            }
        }
    }
}
