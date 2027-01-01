package io.github.datagenplorix.commonbase.system.security;

/**
 * Requested entity does not exist; mapped to HTTP 404 with error code
 * {@code not_found}.
 */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String message) {
        super(message);
    }
}
