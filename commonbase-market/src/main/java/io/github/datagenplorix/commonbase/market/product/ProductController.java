package io.github.datagenplorix.commonbase.market.product;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Product management endpoints (Phase 8). Management list/detail require any
 * of the product management authorities ({@code create/update/submit/review/
 * offline}) — the catalog read authority alone is not enough to see
 * DRAFT/PENDING_REVIEW/OFFLINE products. Mutations are audited as
 * {@code MKT_PRODUCT_CREATE/UPDATE/SUBMIT/REVIEW/OFFLINE}.
 */
@RestController
@RequestMapping("/api/v1/market/products")
public class ProductController {

    private static final String ANY_PRODUCT_MANAGEMENT =
            "hasAnyAuthority('market:product:create', 'market:product:update', 'market:product:submit',"
                    + " 'market:product:review', 'market:product:offline')";

    private final ProductService productService;

    public ProductController(ProductService productService) {
        this.productService = productService;
    }

    @GetMapping
    @PreAuthorize(ANY_PRODUCT_MANAGEMENT)
    public PageResult<ProductView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return productService.list(keyword, status, category, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize(ANY_PRODUCT_MANAGEMENT)
    public ProductDetailView get(@PathVariable UUID id) {
        return productService.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('market:product:create')")
    public ProductDetailView create(
            @RequestBody CreateProductRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return productService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('market:product:update')")
    public ProductDetailView update(
            @PathVariable UUID id,
            @RequestBody UpdateProductRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return productService.update(id, request, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/submit")
    @PreAuthorize("hasAuthority('market:product:submit')")
    public ProductDetailView submit(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return productService.submit(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/review")
    @PreAuthorize("hasAuthority('market:product:review')")
    public ProductDetailView review(
            @PathVariable UUID id,
            @RequestBody ReviewProductRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return productService.review(id, request, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/offline")
    @PreAuthorize("hasAuthority('market:product:offline')")
    public ProductDetailView offline(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return productService.offline(id, AuditContext.from(authentication, httpRequest));
    }
}
