package io.github.datagenplorix.commonbase.governance.source;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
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

import io.github.datagenplorix.commonbase.governance.connector.ConnectionTestResult;
import io.github.datagenplorix.commonbase.governance.metadata.MetadataSyncRunView;
import io.github.datagenplorix.commonbase.governance.metadata.MetadataSyncService;
import io.github.datagenplorix.commonbase.governance.metadata.SyncDataSourceRequest;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Governance data source endpoints (Phase 4A): CRUD, connection testing,
 * schema discovery, metadata sync and sync history.
 */
@RestController
@RequestMapping("/api/v1/governance")
public class DataSourceController {

    private final DataSourceService dataSourceService;
    private final MetadataSyncService metadataSyncService;

    public DataSourceController(
            DataSourceService dataSourceService, MetadataSyncService metadataSyncService) {
        this.dataSourceService = dataSourceService;
        this.metadataSyncService = metadataSyncService;
    }

    @GetMapping("/source-types")
    @PreAuthorize("hasAuthority('governance:source:read')")
    public SourceTypeListResponse sourceTypes() {
        return dataSourceService.sourceTypes();
    }

    @GetMapping("/data-sources")
    @PreAuthorize("hasAuthority('governance:source:read')")
    public PageResult<DataSourceView> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sourceType,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return dataSourceService.list(keyword, sourceType, enabled, page, size);
    }

    @PostMapping("/data-sources")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:source:create')")
    public DataSourceView create(
            @RequestBody CreateDataSourceRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return dataSourceService.create(request, AuditContext.from(authentication, httpRequest));
    }

    @GetMapping("/data-sources/{id}")
    @PreAuthorize("hasAuthority('governance:source:read')")
    public DataSourceView get(@PathVariable long id) {
        return dataSourceService.get(id);
    }

    @PutMapping("/data-sources/{id}")
    @PreAuthorize("hasAuthority('governance:source:update')")
    public DataSourceView update(
            @PathVariable long id,
            @RequestBody UpdateDataSourceRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return dataSourceService.update(id, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/data-sources/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('governance:source:delete')")
    public void delete(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        dataSourceService.delete(id, AuditContext.from(authentication, httpRequest));
    }

    @PostMapping("/data-sources/{id}/test")
    @PreAuthorize("hasAuthority('governance:source:test')")
    public ConnectionTestResult test(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return dataSourceService.testConnection(id, AuditContext.from(authentication, httpRequest));
    }

    @GetMapping("/data-sources/{id}/schemas")
    @PreAuthorize("hasAuthority('governance:source:read')")
    public SchemaListResponse schemas(@PathVariable long id) {
        return new SchemaListResponse(dataSourceService.listSchemas(id));
    }

    @PostMapping("/data-sources/{id}/sync")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:source:sync')")
    public MetadataSyncRunView sync(
            @PathVariable long id,
            @RequestBody(required = false) SyncDataSourceRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        AuditContext context = AuditContext.from(authentication, httpRequest);
        return metadataSyncService.sync(
                id, request == null ? null : request.schemas(), context.actor(), context);
    }

    @GetMapping("/data-sources/{id}/sync-runs")
    @PreAuthorize("hasAuthority('governance:source:read')")
    public PageResult<MetadataSyncRunView> syncRuns(
            @PathVariable long id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return metadataSyncService.listRuns(id, page, size);
    }
}
