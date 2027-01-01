package io.github.datagenplorix.commonbase.market.product;

import java.util.UUID;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Consumer-facing product catalog: only PUBLISHED products, read from the
 * published version snapshot. Allowed-field metadata is filtered/marked for
 * the current user's QUERY data policy; the engine stays authoritative at
 * delivery time.
 */
@RestController
@RequestMapping("/api/v1/market/catalog")
public class MarketCatalogController {

    private final ProductService productService;

    public MarketCatalogController(ProductService productService) {
        this.productService = productService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('market:product:read')")
    public PageResult<ProductCatalogView> catalog(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            Authentication authentication) {
        return productService.catalog(keyword, category, page, size, authentication.getName());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('market:product:read')")
    public ProductCatalogDetailView detail(@PathVariable UUID id, Authentication authentication) {
        return productService.catalogDetail(id, authentication.getName());
    }
}
