package io.github.datagenplorix.commonbase.system.security;

/**
 * Invalid request parameters or payload; mapped to HTTP 400 with error code
 * {@code bad_request}.
 */
public class BadRequestException extends RuntimeException {

    public BadRequestException(String message) {
        super(message);
    }
}
