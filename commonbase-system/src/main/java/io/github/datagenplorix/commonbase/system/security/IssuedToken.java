package io.github.datagenplorix.commonbase.system.security;

import java.time.Instant;

public record IssuedToken(String value, Instant expiresAt, long expiresInSeconds) {
}
