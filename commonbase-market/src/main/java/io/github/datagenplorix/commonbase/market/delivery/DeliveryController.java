package io.github.datagenplorix.commonbase.market.delivery;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.analytics.query.DatasetQueryRequest;
import io.github.datagenplorix.commonbase.analytics.query.QueryPageResult;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;

/**
 * Product delivery endpoints (Phase 8):
 * <ul>
 *   <li>{@code POST /products/{id}/query} — {@code market:delivery:query},
 *       PUBLISHED API product + active grant; returns the analytics
 *       {@link QueryPageResult} unchanged;</li>
 *   <li>{@code POST /products/{id}/export} — {@code market:delivery:export},
 *       PUBLISHED FILE product + active grant; returns {@code text/csv} with
 *       a {@code Content-Disposition} filename and {@code X-Export-Max-Rows}.</li>
 * </ul>
 *
 * <p>Consumers need no analytics API authority. The authenticated user is
 * passed to the analytics service so the engine applies column data policies
 * and writes its own QUERY/EXPORT/POLICY_* audit rows. Market adds
 * {@code MKT_DELIVERY_QUERY}/{@code MKT_DELIVERY_EXPORT} audits (success and
 * failed attempts). No raw SQL is accepted; filters/sort are restricted to the
 * published product version's allowed fields.</p>
 */
@RestController
@RequestMapping("/api/v1/market/products")
public class DeliveryController {

    /** Response header exposing the engine row cap applied to CSV exports. */
    static final String EXPORT_MAX_ROWS_HEADER = "X-Export-Max-Rows";

    private final DeliveryService deliveryService;

    public DeliveryController(DeliveryService deliveryService) {
        this.deliveryService = deliveryService;
    }

    @PostMapping("/{id}/query")
    @PreAuthorize("hasAuthority('market:delivery:query')")
    public QueryPageResult query(
            @PathVariable UUID id,
            @RequestBody DatasetQueryRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return deliveryService.query(
                id, request, authentication.getName(), AuditContext.from(authentication, httpRequest));
    }

    /**
     * CSV export. The CSV is generated through the engine into a buffer first
     * so validation, authorization and engine failures still return the
     * uniform JSON error body. The engine caps rows at
     * {@code commonbase.engine.max-rows} (default 1000); the cap is exposed in
     * {@code X-Export-Max-Rows} and "truncated" is recorded by the engine's
     * EXPORT audit, while MKT_DELIVERY_EXPORT records the delivered byte count.
     */
    @PostMapping("/{id}/export")
    @PreAuthorize("hasAuthority('market:delivery:export')")
    public ResponseEntity<byte[]> export(
            @PathVariable UUID id,
            @RequestBody DatasetQueryRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        ExportedCsv exported = deliveryService.export(
                id, request, authentication.getName(), AuditContext.from(authentication, httpRequest));
        byte[] csv = exported.content();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("product-" + exported.productCode() + "-v" + exported.versionNo() + ".csv",
                        StandardCharsets.UTF_8)
                .build());
        headers.set(EXPORT_MAX_ROWS_HEADER, String.valueOf(exported.maxRows()));
        headers.setContentLength(csv.length);
        return new ResponseEntity<>(csv, headers, HttpStatus.OK);
    }
}
