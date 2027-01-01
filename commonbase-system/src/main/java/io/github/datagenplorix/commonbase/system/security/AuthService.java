package io.github.datagenplorix.commonbase.system.security;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.rbac.AccessSnapshot;
import io.github.datagenplorix.commonbase.system.rbac.MenuNode;
import io.github.datagenplorix.commonbase.system.rbac.RbacService;
import io.github.datagenplorix.commonbase.system.rbac.RoleRef;
import io.github.datagenplorix.commonbase.system.user.SysUser;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

/**
 * Database-backed login and current-user lookup. Successful and failed logins
 * are written to the audit log.
 */
@Service
public class AuthService {

    private static final String ACTION_LOGIN = "LOGIN";
    private static final String RESOURCE_TYPE_SESSION = "session";
    private static final String TOKEN_TYPE_BEARER = "Bearer";
    private static final int PASSWORD_MAX_BYTES = 72;

    private final SysUserRepository userRepository;
    private final RbacService rbacService;
    private final JwtTokenService jwtTokenService;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final LoginAttemptService loginAttemptService;
    private final String unknownUserPasswordHash;

    public AuthService(
            SysUserRepository userRepository,
            RbacService rbacService,
            JwtTokenService jwtTokenService,
            PasswordEncoder passwordEncoder,
            AuditService auditService,
            LoginAttemptService loginAttemptService) {
        this.userRepository = userRepository;
        this.rbacService = rbacService;
        this.jwtTokenService = jwtTokenService;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.loginAttemptService = loginAttemptService;
        // Keeps the unknown-user path close to the wrong-password path in cost.
        this.unknownUserPasswordHash = passwordEncoder.encode("commonbase-unknown-user-timing-equalizer");
    }

    public TokenResponse login(LoginRequest request, String clientIp, String requestId) {
        String rawUsername = request == null ? null : request.username();
        String password = request == null ? null : request.password();
        if (rawUsername == null || rawUsername.isBlank() || password == null || password.isBlank()) {
            auditLogin("anonymous", AuditResult.FAILED, "invalid_request", clientIp, requestId);
            throw new InvalidLoginRequestException("Username and password are required");
        }
        String username = rawUsername.trim();
        OptionalLong retryAfter = loginAttemptService.retryAfterSeconds(username, clientIp);
        if (retryAfter.isPresent()) {
            auditLogin(username, AuditResult.DENIED, "rate_limited", clientIp, requestId);
            throw new TooManyRequestsException(retryAfter.getAsLong());
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > PASSWORD_MAX_BYTES) {
            loginAttemptService.recordFailure(username, clientIp);
            auditLogin(username, AuditResult.FAILED, "invalid_credentials", clientIp, requestId);
            throw new InvalidCredentialsException();
        }

        Optional<SysUser> found = userRepository.findByUsername(username);
        if (found.isEmpty()) {
            passwordEncoder.matches(password, unknownUserPasswordHash);
            loginAttemptService.recordFailure(username, clientIp);
            auditLogin(username, AuditResult.FAILED, "invalid_credentials", clientIp, requestId);
            throw new InvalidCredentialsException();
        }

        SysUser user = found.get();
        boolean passwordMatches = passwordEncoder.matches(password, user.getPasswordHash());
        if (!user.isEnabled() || !passwordMatches) {
            loginAttemptService.recordFailure(user.getUsername(), clientIp);
            auditLogin(
                    user.getUsername(),
                    AuditResult.FAILED,
                    user.isEnabled() ? "invalid_credentials" : "user_disabled",
                    clientIp,
                    requestId);
            throw new InvalidCredentialsException();
        }

        AccessSnapshot access = rbacService.loadAccess(user.getUsername())
                .filter(AccessSnapshot::enabled)
                .orElseThrow(InvalidCredentialsException::new);
        List<String> roles = access.roles().stream().map(RoleRef::code).toList();
        IssuedToken issuedToken = jwtTokenService.issue(user.getUsername(), user.getDisplayName(), roles);
        loginAttemptService.recordSuccess(user.getUsername(), clientIp);
        auditLogin(user.getUsername(), AuditResult.SUCCESS, "login", clientIp, requestId);
        return new TokenResponse(
                issuedToken.value(),
                TOKEN_TYPE_BEARER,
                issuedToken.expiresInSeconds(),
                user.getUsername());
    }

    @Transactional(readOnly = true)
    public MeResponse me(String username) {
        AccessSnapshot access = rbacService.loadAccess(username)
                .filter(AccessSnapshot::enabled)
                .orElseThrow(InvalidCredentialsException::new);
        List<MenuNode> menus = rbacService.loadMenuTree(access);
        return new MeResponse(
                access.id(),
                access.username(),
                access.displayName(),
                access.enabled(),
                access.roles().stream().map(RoleRef::code).toList(),
                access.permissions(),
                menus);
    }

    private void auditLogin(String actor, AuditResult result, String detail, String clientIp, String requestId) {
        auditService.record(new AuditEvent(
                actor,
                ACTION_LOGIN,
                RESOURCE_TYPE_SESSION,
                null,
                result,
                requestId,
                clientIp,
                detail));
    }
}
