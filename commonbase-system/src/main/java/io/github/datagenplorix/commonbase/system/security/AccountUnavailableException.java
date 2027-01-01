package io.github.datagenplorix.commonbase.system.security;

import org.springframework.security.authentication.BadCredentialsException;

/**
 * Raised by {@link DatabaseJwtAuthenticationConverter} when a correctly signed
 * and unexpired token belongs to a user that is disabled or no longer exists.
 * Carrying the verified subject lets the 401 entry point audit the failure
 * under the account name without trusting unverified token claims.
 */
public class AccountUnavailableException extends BadCredentialsException {

    private final String username;

    public AccountUnavailableException(String username) {
        super("User is disabled or no longer exists");
        this.username = username;
    }

    public String username() {
        return username;
    }
}
