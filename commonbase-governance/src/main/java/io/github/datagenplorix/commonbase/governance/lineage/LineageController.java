package io.github.datagenplorix.commonbase.governance.lineage;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;

@RestController
@RequestMapping("/api/v1/governance/lineage")
public class LineageController {

    private final LineageService lineageService;

    public LineageController(LineageService lineageService) {
        this.lineageService = lineageService;
    }

    @GetMapping("/assets/{assetId}")
    @PreAuthorize("hasAuthority('governance:lineage:read')")
    public AssetLineageGraph assetGraph(
            @PathVariable UUID assetId,
            @RequestParam(defaultValue = "BOTH") String direction,
            @RequestParam(defaultValue = "3") Integer depth) {
        return lineageService.assetGraph(assetId, direction, depth);
    }

    @GetMapping("/columns/{columnId}")
    @PreAuthorize("hasAuthority('governance:lineage:read')")
    public ColumnLineageGraph columnGraph(
            @PathVariable UUID columnId,
            @RequestParam(defaultValue = "BOTH") String direction,
            @RequestParam(defaultValue = "3") Integer depth) {
        return lineageService.columnGraph(columnId, direction, depth);
    }

    @PostMapping("/edges")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:lineage:manage')")
    public LineageEdgeView addEdge(
            @RequestBody CreateLineageEdgeRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return lineageService.addManualEdge(request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/edges/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('governance:lineage:manage')")
    public void deleteEdge(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        lineageService.deleteManualEdge(id, AuditContext.from(authentication, httpRequest));
    }
}
