package io.github.datagenplorix.commonbase.market.grant;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Grant endpoints (Phase 8).
 *
 * <ul>
 *   <li>{@code GET /grants/mine} — {@code market:grant:read}, current user only.</li>
 *   <li>{@code GET /grants} — all grants for the grant management page:
 *       {@code market:grant:revoke}, {@code market:request:approve} or the
 *       {@code ADMIN} role (management read). The plain {@code market:grant:read}
 *       authority only exposes the caller's own grants.</li>
 *   <li>{@code POST /grants/{id}/revoke} — {@code market:grant:revoke}.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/market/grants")
public class GrantController {

    private static final String GRANT_MANAGEMENT_READ =
            "hasAnyAuthority('market:grant:revoke', 'market:request:approve', 'ROLE_ADMIN')";

    private final GrantService grantService;

    public GrantController(GrantService grantService) {
        this.grantService = grantService;
    }

    @GetMapping("/mine")
    @PreAuthorize("hasAuthority('market:grant:read')")
    public PageResult<GrantView> mine(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        return grantService.mine(status, page, size, authentication.getName());
    }

    @GetMapping
    @PreAuthorize(GRANT_MANAGEMENT_READ)
    public PageResult<GrantView> all(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return grantService.all(status, page, size);
    }

    @PostMapping("/{id}/revoke")
    @PreAuthorize("hasAuthority('market:grant:revoke')")
    public GrantView revoke(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return grantService.revoke(id, AuditContext.from(authentication, httpRequest));
    }
}
