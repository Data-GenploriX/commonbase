package io.github.datagenplorix.commonbase.governance.catalog;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Governance asset catalog endpoints (Phase 4A).
 */
@RestController
@RequestMapping("/api/v1/governance/assets")
public class CatalogController {

    private final CatalogService catalogService;

    public CatalogController(CatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('governance:asset:read')")
    public PageResult<AssetView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String assetType,
            @RequestParam(required = false) Long sourceId,
            @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Long classificationId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return catalogService.list(
                keyword, assetType, sourceId, active, enabled, classificationId, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('governance:asset:read')")
    public AssetDetailView get(@PathVariable UUID id) {
        return catalogService.get(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('governance:asset:update')")
    public AssetView update(
            @PathVariable UUID id,
            @RequestBody UpdateAssetRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return catalogService.update(id, request, AuditContext.from(authentication, httpRequest));
    }
}
