package io.github.datagenplorix.commonbase.system.security;

public class InvalidLoginRequestException extends RuntimeException {

    public InvalidLoginRequestException(String message) {
        super(message);
    }
}
