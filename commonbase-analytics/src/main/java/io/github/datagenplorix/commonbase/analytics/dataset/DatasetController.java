package io.github.datagenplorix.commonbase.analytics.dataset;

import java.io.ByteArrayOutputStream;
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
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.analytics.query.DatasetQueryRequest;
import io.github.datagenplorix.commonbase.analytics.query.DatasetQueryService;
import io.github.datagenplorix.commonbase.analytics.query.QueryPageResult;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Phase 6A dataset endpoints: CRUD, controlled query and CSV export. Query and
 * export always execute through the Phase 5 engine (permissions, masking,
 * audit, CSV safety); this controller never evaluates data policies itself.
 */
@RestController
@RequestMapping("/api/v1/analytics/datasets")
public class DatasetController {

    /** Response header exposing the engine row cap applied to CSV exports. */
    static final String EXPORT_MAX_ROWS_HEADER = "X-Export-Max-Rows";

    private final DatasetService datasetService;
    private final DatasetQueryService datasetQueryService;
    private final QueryProperties queryProperties;

    public DatasetController(
            DatasetService datasetService,
            DatasetQueryService datasetQueryService,
            QueryProperties queryProperties) {
        this.datasetService = datasetService;
        this.datasetQueryService = datasetQueryService;
        this.queryProperties = queryProperties;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('analytics:dataset:read')")
    public PageResult<DatasetView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return datasetService.list(keyword, enabled, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('analytics:dataset:read')")
    public DatasetDetailView get(@PathVariable UUID id, Authentication authentication) {
        return datasetService.get(id, authentication.getName());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('analytics:dataset:create')")
    public DatasetDetailView create(
            @RequestBody CreateDatasetRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return datasetService.create(
                request,
                authentication.getName(),
                AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('analytics:dataset:update')")
    public DatasetDetailView update(
            @PathVariable UUID id,
            @RequestBody UpdateDatasetRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return datasetService.update(
                id,
                request,
                authentication.getName(),
                AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('analytics:dataset:delete')")
    public void delete(
            @PathVariable UUID id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        datasetService.delete(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/{id}/query")
    @PreAuthorize("hasAuthority('analytics:dataset:query')")
    public QueryPageResult query(
            @PathVariable UUID id,
            @RequestBody DatasetQueryRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return datasetQueryService.query(
                id, request, authentication.getName(), AuditContext.from(authentication, httpRequest));
    }

    /**
     * CSV export. The CSV is generated through the engine (action EXPORT) into
     * a buffer first, so validation/permission failures still produce the
     * uniform JSON error body instead of a truncated CSV. The engine caps the
     * row count at its configured {@code commonbase.engine.max-rows} (default
     * 1000) and never writes a temporary file; the cap is exposed in the
     * {@code X-Export-Max-Rows} response header and whether more rows were
     * dropped is recorded as {@code truncated} in the engine's EXPORT audit
     * detail.
     */
    @PostMapping("/{id}/export")
    @PreAuthorize("hasAuthority('analytics:dataset:export')")
    public ResponseEntity<byte[]> export(
            @PathVariable UUID id,
            @RequestBody DatasetQueryRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        datasetQueryService.exportCsv(
                id,
                request,
                authentication.getName(),
                AuditContext.from(authentication, httpRequest),
                buffer);
        byte[] csv = buffer.toByteArray();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("dataset-" + id + ".csv", StandardCharsets.UTF_8)
                .build());
        headers.set(EXPORT_MAX_ROWS_HEADER, String.valueOf(queryProperties.getMaxRows()));
        headers.setContentLength(csv.length);
        return new ResponseEntity<>(csv, headers, HttpStatus.OK);
    }
}
