package io.github.datagenplorix.commonbase.governance.quality;

import java.util.UUID;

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

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.PageResult;

@RestController
@RequestMapping("/api/v1/governance/quality")
public class QualityController {

    private final QualityService qualityService;
    private final QualityRunService qualityRunService;

    public QualityController(QualityService qualityService, QualityRunService qualityRunService) {
        this.qualityService = qualityService;
        this.qualityRunService = qualityRunService;
    }

    @GetMapping("/rules")
    @PreAuthorize("hasAuthority('governance:quality:read')")
    public PageResult<QualityRuleView> listRules(
            @RequestParam(required = false) UUID assetId,
            @RequestParam(required = false) UUID columnId,
            @RequestParam(required = false) String ruleType,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return qualityService.listRules(assetId, columnId, ruleType, enabled, page, size);
    }

    @GetMapping("/rules/{id}")
    @PreAuthorize("hasAuthority('governance:quality:read')")
    public QualityRuleView getRule(@PathVariable long id) {
        return qualityService.getRule(id);
    }

    @PostMapping("/rules")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:quality:manage')")
    public QualityRuleView createRule(
            @RequestBody QualityRuleRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return qualityService.createRule(request, AuditContext.from(authentication, httpRequest));
    }

    @PutMapping("/rules/{id}")
    @PreAuthorize("hasAuthority('governance:quality:manage')")
    public QualityRuleView updateRule(
            @PathVariable long id,
            @RequestBody QualityRuleRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return qualityService.updateRule(id, request, AuditContext.from(authentication, httpRequest));
    }

    @DeleteMapping("/rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('governance:quality:manage')")
    public void deleteRule(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        qualityService.deleteRule(id, AuditContext.from(authentication, httpRequest));
    }

    @GetMapping("/results")
    @PreAuthorize("hasAuthority('governance:quality:read')")
    public PageResult<QualityResultView> listResults(
            @RequestParam(required = false) Long ruleId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return qualityService.listResults(ruleId, status, page, size);
    }

    @PostMapping("/rules/{id}/run")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:quality:run')")
    public QualityCheckRunView runRule(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return qualityRunService.runRule(id, AuditContext.from(authentication, httpRequest));
    }

    @GetMapping("/check-runs")
    @PreAuthorize("hasAuthority('governance:quality:read')")
    public PageResult<QualityCheckRunView> listCheckRuns(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return qualityRunService.listCheckRuns(page, size);
    }

    @PostMapping("/checks")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('governance:quality:run')")
    public QualityCheckRunView runChecks(
            @RequestBody QualityCheckRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest) {
        return qualityRunService.runChecks(request, AuditContext.from(authentication, httpRequest));
    }
}
