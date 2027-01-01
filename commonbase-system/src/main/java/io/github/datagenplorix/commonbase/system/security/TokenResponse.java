package io.github.datagenplorix.commonbase.system.security;

public record TokenResponse(String token, String tokenType, long expiresIn, String username) {

    @Override
    public String toString() {
        return "TokenResponse[token=***, tokenType=" + tokenType + ", expiresIn=" + expiresIn
                + ", username=" + username + "]";
    }
}
