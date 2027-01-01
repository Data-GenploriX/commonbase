package io.github.datagenplorix.commonbase.system.security;

/**
 * The authenticated caller is not allowed to perform the requested operation,
 * for example a non-ADMIN trying to grant or modify the ADMIN role. Mapped to
 * HTTP 403 with error code {@code forbidden}.
 */
public class ForbiddenException extends RuntimeException {

    public ForbiddenException(String message) {
        super(message);
    }
}
