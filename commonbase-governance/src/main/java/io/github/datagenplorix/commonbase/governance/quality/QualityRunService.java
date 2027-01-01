package io.github.datagenplorix.commonbase.governance.quality;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskRequest;
import io.github.datagenplorix.commonbase.scheduler.api.ManualTaskService;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Quality check trigger and batch history (Phase 7D). Runs go through
 * {@link ManualTaskService} with stable manual-only task codes and handler
 * {@code governance.quality-check}; the handler writes the same
 * {@code gov_quality_check_run} row identified by the scheduler run id.
 *
 * <p>Trigger methods are intentionally not transactional so the scheduler run
 * is committed before the async handler starts; the QUEUED batch row is
 * ensured afterwards.</p>
 *
 * <p>Every manual quality run is created with a finite task timeout
 * ({@value #DEFAULT_TASK_TIMEOUT_SECONDS}s by default) while each aggregate
 * SQL statement keeps its own 30s query timeout.</p>
 */
@Service
public class QualityRunService {

    static final String RULE_TASK_PREFIX = "gov.quality.rule.";
    static final String ASSET_TASK_PREFIX = "gov.quality.asset.";
    static final String RULES_TASK_PREFIX = "gov.quality.rules.";
    static final int DEFAULT_TASK_TIMEOUT_SECONDS = 3600;
    private static final int MAX_NAME_LENGTH = 128;
    private static final int MAX_ACTOR_LENGTH = 64;
    private static final int MAX_DETAIL_LENGTH = 1024;

    private final QualityRepository qualityRepository;
    private final QualityCheckRunRepository checkRunRepository;
    private final ManualTaskService manualTaskService;
    private final AuditService auditService;

    public QualityRunService(
            QualityRepository qualityRepository,
            QualityCheckRunRepository checkRunRepository,
            ManualTaskService manualTaskService,
            AuditService auditService) {
        this.qualityRepository = qualityRepository;
        this.checkRunRepository = checkRunRepository;
        this.manualTaskService = manualTaskService;
        this.auditService = auditService;
    }

    public QualityCheckRunView runRule(long ruleId, AuditContext context) {
        QualityRepository.RuleRow rule = qualityRepository.findRule(ruleId)
                .orElseThrow(() -> new NotFoundException("quality rule not found: " + ruleId));
        if (!rule.enabled()) {
            throw new ConflictException("quality rule is disabled: " + ruleId);
        }
        String actor = actor(context);
        String taskCode = RULE_TASK_PREFIX + ruleId;
        TaskRun run = manualTaskService.trigger(
                new ManualTaskRequest(
                        taskCode,
                        truncate("quality check " + rule.name(), MAX_NAME_LENGTH),
                        QualityCheckTaskHandler.TYPE,
                        Map.of("ruleId", ruleId),
                        DEFAULT_TASK_TIMEOUT_SECONDS),
                actor);
        String ruleIdsJson = writeIds(List.of(ruleId));
        checkRunRepository.ensureQueued(
                run.runId(),
                taskCode,
                null,
                ruleIdsJson,
                toOperationStatus(run.status()),
                run.startedAt(),
                run.finishedAt(),
                actor);
        auditService.record(context.success(
                "GOV_QUALITY_CHECK_RUN",
                "quality_check_run",
                run.runId().toString(),
                truncate("trigger=MANUAL; taskCode=" + taskCode + "; ruleId=" + ruleId,
                        MAX_DETAIL_LENGTH)));
        return requireRun(run.runId());
    }

    public QualityCheckRunView runChecks(QualityCheckRequest request, AuditContext context) {
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        List<Long> ruleIds = normalizeRuleIds(request.ruleIds());
        UUID assetId = request.assetId();
        if (ruleIds.isEmpty() && assetId == null) {
            throw new BadRequestException("assetId or ruleIds is required");
        }
        if (assetId != null && qualityRepository.findAsset(assetId).isEmpty()) {
            throw new NotFoundException("asset not found: " + assetId);
        }
        for (Long ruleId : ruleIds) {
            if (qualityRepository.findRule(ruleId).isEmpty()) {
                throw new NotFoundException("quality rule not found: " + ruleId);
            }
        }
        String actor = actor(context);
        String taskCode;
        String label;
        if (ruleIds.isEmpty()) {
            taskCode = ASSET_TASK_PREFIX + assetId;
            label = "quality check asset " + assetId;
        } else if (assetId == null) {
            String digest = digest(ruleIds);
            taskCode = RULES_TASK_PREFIX + digest;
            label = "quality check rules " + digest;
        } else {
            String digest = digest(ruleIds);
            taskCode = ASSET_TASK_PREFIX + assetId + ".rules." + digest;
            label = "quality check asset " + assetId + " rules " + digest;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        if (assetId != null) {
            params.put("assetId", assetId.toString());
        }
        if (!ruleIds.isEmpty()) {
            params.put("ruleIds", ruleIds);
        }
        TaskRun run = manualTaskService.trigger(
                new ManualTaskRequest(
                        taskCode,
                        truncate(label, MAX_NAME_LENGTH),
                        QualityCheckTaskHandler.TYPE,
                        params,
                        DEFAULT_TASK_TIMEOUT_SECONDS),
                actor);
        String ruleIdsJson = writeIds(ruleIds);
        checkRunRepository.ensureQueued(
                run.runId(),
                taskCode,
                assetId,
                ruleIdsJson,
                toOperationStatus(run.status()),
                run.startedAt(),
                run.finishedAt(),
                actor);
        StringBuilder detail = new StringBuilder("trigger=MANUAL; taskCode=").append(taskCode);
        if (assetId != null) {
            detail.append("; assetId=").append(assetId);
        }
        if (!ruleIds.isEmpty()) {
            detail.append("; ruleIds=").append(ruleIds);
        }
        auditService.record(context.success(
                "GOV_QUALITY_CHECK_RUN",
                "quality_check_run",
                run.runId().toString(),
                truncate(detail.toString(), MAX_DETAIL_LENGTH)));
        return requireRun(run.runId());
    }

    public PageResult<QualityCheckRunView> listCheckRuns(int page, int size) {
        PageResult.requireValidPage(page, size);
        long total = checkRunRepository.count();
        long offset = (long) (page - 1) * size;
        return new PageResult<>(checkRunRepository.findPage(size, offset), total, page, size);
    }

    private QualityCheckRunView requireRun(UUID runId) {
        return checkRunRepository.find(runId)
                .orElseThrow(() -> new NotFoundException("quality check run not found: " + runId));
    }

    private static List<Long> normalizeRuleIds(List<Long> raw) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        if (raw == null) {
            return List.of();
        }
        for (Long id : raw) {
            if (id == null) {
                throw new BadRequestException("ruleIds must not contain null");
            }
            if (id <= 0) {
                throw new BadRequestException("ruleIds must contain positive ids");
            }
            ids.add(id);
        }
        return new ArrayList<>(ids);
    }

    private static String digest(List<Long> ruleIds) {
        List<Long> sorted = new ArrayList<>(ruleIds);
        Collections.sort(sorted);
        String joined = sorted.stream().map(String::valueOf).collect(Collectors.joining(","));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(joined.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder();
            for (int index = 0; index < 8; index++) {
                builder.append(String.format("%02x", hash[index]));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static String writeIds(List<Long> ids) {
        try {
            if (ids == null || ids.isEmpty()) {
                return "[]";
            }
            return "[" + ids.stream().map(String::valueOf).collect(Collectors.joining(", ")) + "]";
        } catch (RuntimeException exception) {
            throw new IllegalStateException("failed to serialize rule ids", exception);
        }
    }

    private static String toOperationStatus(TaskStatus status) {
        if (status == null) {
            return "QUEUED";
        }
        return switch (status) {
            case QUEUED -> "QUEUED";
            case RUNNING -> "RUNNING";
            case SUCCEEDED -> "SUCCEEDED";
            case FAILED -> "FAILED";
            case CANCELED -> "CANCELLED";
        };
    }

    private static String actor(AuditContext context) {
        String actor = context == null || context.actor() == null || context.actor().isBlank()
                ? "system"
                : context.actor().trim();
        return actor.length() <= MAX_ACTOR_LENGTH ? actor : actor.substring(0, MAX_ACTOR_LENGTH);
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
