package io.github.datagenplorix.commonbase.system.security;

/**
 * Business conflict such as a duplicate code or a resource that still has
 * children; mapped to HTTP 409 with error code {@code conflict}.
 */
public class ConflictException extends RuntimeException {

    public ConflictException(String message) {
        super(message);
    }
}
