package io.github.datagenplorix.commonbase.governance.quality;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnectionResolver;
import io.github.datagenplorix.commonbase.scheduler.api.TaskCancelledException;
import io.github.datagenplorix.commonbase.scheduler.api.TaskContext;
import io.github.datagenplorix.commonbase.scheduler.api.TaskTimeoutException;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

/**
 * Executes quality checks for {@code governance.quality-check}.
 *
 * <p>The system identity is used (the user column data-permission policies are
 * deliberately not applied) and only read-only aggregate queries are sent to
 * the checked asset's data source. No checked data value is ever returned,
 * logged or persisted; results contain counts/thresholds only.</p>
 *
 * <p>Rule parameter conventions (JSON object in {@code gov_quality_rule.params}):</p>
 * <ul>
 *   <li>{@code NOT_NULL}/{@code UNIQUE}: no parameters;</li>
 *   <li>{@code REGEX}: {@code {"pattern": "<regex>"}} (database regex);</li>
 *   <li>{@code RANGE}: {@code {"min": <number>, "max": <number>}} (at least
 *       one; null values are ignored);</li>
 *   <li>{@code ROW_COUNT}: {@code {"min": <number>, "max": <number>}} (at least
 *       one; the Phase 4 {@code minRows}/{@code maxRows} aliases are accepted
 *       as well).</li>
 * </ul>
 *
 * <p>Result metrics: {@code nullCount} (NOT_NULL), {@code duplicateGroups} /
 * {@code duplicateRows} (UNIQUE), {@code unmatchedCount} (REGEX),
 * {@code outOfRangeCount} (RANGE), {@code rowCount} (ROW_COUNT). Batch status
 * is SUCCEEDED when every rule produced a result (rule FAILED findings are
 * normal check outcomes), FAILED when any rule was missing/disabled/invalid or
 * errored, and CANCELLED when the task was cancelled/timed out. A FAILED batch
 * makes the handler throw so the scheduler marks the run failed.</p>
 *
 * <p>Each aggregate query runs on a read-only connection with a 30-second
 * statement query timeout and a 10-second JDBC login timeout; cancellation and
 * timeout flags are checked before every rule.</p>
 */
@Service
public class QualityExecutionService {

    private static final int QUERY_TIMEOUT_SECONDS = 30;
    private static final int LOGIN_TIMEOUT_SECONDS = 10;
    private static final int MAX_ERROR_LENGTH = 2048;
    private static final int MAX_DETAIL_LENGTH = 1024;
    private static final int MAX_ACTOR_LENGTH = 128;
    /**
     * Durable marker appended to the batch message when the completion audit
     * could not be recorded. The rule results themselves stay truthful; the
     * batch is visibly flagged for reconciliation.
     */
    static final String AUDIT_PENDING_MESSAGE =
            "audit pending: quality check audit could not be recorded; see application ERROR log";

    private final QualityRepository qualityRepository;
    private final QualityCheckRunRepository checkRunRepository;
    private final DataSourceConnectionResolver connectionResolver;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public QualityExecutionService(
            QualityRepository qualityRepository,
            QualityCheckRunRepository checkRunRepository,
            DataSourceConnectionResolver connectionResolver,
            AuditService auditService,
            ObjectMapper objectMapper) {
        this.qualityRepository = qualityRepository;
        this.checkRunRepository = checkRunRepository;
        this.connectionResolver = connectionResolver;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public void execute(TaskContext context) {
        if (context == null) {
            throw new IllegalArgumentException("task context must not be null");
        }
        Instant startedAt = Instant.now();
        UUID runId = context.runId();
        String taskCode = context.taskCode();
        List<Long> requestedRuleIds = parseRuleIds(context.params());
        UUID assetId = parseUuid(context.params().get("assetId"));
        if (requestedRuleIds.isEmpty() && assetId == null) {
            throw new IllegalArgumentException(
                    "params must contain ruleId, ruleIds or assetId");
        }
        List<Long> ruleIds = new ArrayList<>(requestedRuleIds);
        String ruleIdsJson = writeIds(ruleIds);
        String preflightError = null;
        if (ruleIds.isEmpty() && assetId != null) {
            if (qualityRepository.findAsset(assetId).isEmpty()) {
                preflightError = "asset not found: " + assetId;
                ruleIdsJson = "[]";
            } else {
                ruleIds = qualityRepository.findEnabledRulesByAsset(assetId).stream()
                        .map(QualityRepository.RuleRow::id)
                        .toList();
                ruleIdsJson = writeIds(ruleIds);
            }
        }
        checkRunRepository.markRunning(runId, taskCode, assetId, ruleIdsJson, startedAt);
        if (preflightError != null) {
            finishAndAudit(
                    context, runId, taskCode, assetId, ruleIdsJson, "FAILED",
                    0, 0, 0, 0, preflightError, startedAt);
            throw new IllegalStateException(preflightError);
        }
        if (ruleIds.isEmpty()) {
            String message = "no enabled rules for asset " + assetId;
            finishAndAudit(
                    context, runId, taskCode, assetId, ruleIdsJson, "SUCCEEDED",
                    0, 0, 0, 0, message, startedAt);
            context.logger().info("quality check: " + message + "; runId=" + runId);
            return;
        }
        int passed = 0;
        int failed = 0;
        int errors = 0;
        RunStoppedException stoppedSignal = null;
        try {
            for (Long ruleId : ruleIds) {
                if (stopped(context)) {
                    throw new RunStoppedException(context.isTimedOut());
                }
                QualityRepository.RuleRow rule = qualityRepository.findRule(ruleId).orElse(null);
                if (rule == null) {
                    errors++;
                    context.logger().warn("quality rule not found: " + ruleId);
                    continue;
                }
                try {
                    RuleOutcome outcome = evaluate(rule);
                    checkRunRepository.insertResult(
                            ruleId,
                            runId,
                            outcome.status(),
                            outcome.passed(),
                            outcome.metricsJson(),
                            outcome.message(),
                            Instant.now());
                    if (outcome.passed()) {
                        passed++;
                    } else {
                        failed++;
                    }
                    context.logger().info("quality rule " + ruleId + " " + outcome.status()
                            + " type=" + rule.ruleType());
                } catch (RunStoppedException exception) {
                    throw exception;
                } catch (RuntimeException error) {
                    if (stopped(context)) {
                        throw new RunStoppedException(context.isTimedOut());
                    }
                    String message = truncate(sanitize(error), MAX_ERROR_LENGTH);
                    checkRunRepository.insertResult(
                            ruleId, runId, "ERROR", false, null, message, Instant.now());
                    errors++;
                    context.logger().warn("quality rule " + ruleId + " ERROR: " + message);
                }
            }
        } catch (RunStoppedException exception) {
            stoppedSignal = exception;
        } catch (RuntimeException error) {
            // Batch-level failure while recording results (e.g. bookkeeping DB error).
            String message = truncate(sanitize(error), MAX_ERROR_LENGTH);
            try {
                boolean audited =
                        recordAudit(context, runId, taskCode, "FAILED", ruleIds.size(), passed, failed, errors);
                String batchMessage = audited ? message : withAuditPending(message);
                checkRunRepository.finish(
                        runId, taskCode, assetId, ruleIdsJson, "FAILED", ruleIds.size(),
                        passed, failed, errors, batchMessage, startedAt, Instant.now());
            } catch (RuntimeException ignored) {
                // the original failure is reported below
            }
            throw new IllegalStateException(message);
        }
        int ruleCount = ruleIds.size();
        String summary = "rules=" + ruleCount
                + "; passed=" + passed
                + "; failed=" + failed
                + "; errors=" + errors;
        if (stoppedSignal != null) {
            boolean timedOut = context.isTimedOut() || stoppedSignal.timedOut();
            String message = timedOut ? "quality check timed out" : "quality check cancelled";
            finishAndAudit(
                    context, runId, taskCode, assetId, ruleIdsJson, "CANCELLED",
                    ruleCount, passed, failed, errors, message, startedAt);
            context.logger().warn(message + ": runId=" + runId + "; " + summary);
            if (timedOut) {
                throw new TaskTimeoutException(message + ": " + runId);
            }
            throw new TaskCancelledException(message + ": " + runId);
        }
        String status = errors > 0 ? "FAILED" : "SUCCEEDED";
        finishAndAudit(
                context, runId, taskCode, assetId, ruleIdsJson, status,
                ruleCount, passed, failed, errors, summary, startedAt);
        context.logger().info("quality check " + status + ": runId=" + runId + "; " + summary);
        if (errors > 0) {
            throw new IllegalStateException("quality check completed with errors: " + summary);
        }
    }

    private RuleOutcome evaluate(QualityRepository.RuleRow rule) {
        if (!rule.enabled()) {
            throw new QualityRunException("rule is disabled: " + rule.id());
        }
        QualityRuleType type;
        try {
            type = QualityRuleType.parse(rule.ruleType());
        } catch (RuntimeException exception) {
            throw new QualityRunException("unsupported rule type: " + rule.ruleType());
        }
        QualityRepository.AssetRow asset = qualityRepository.findAsset(rule.assetId())
                .orElseThrow(() -> new QualityRunException("asset not found: " + rule.assetId()));
        if (!"PHYSICAL_TABLE".equals(asset.assetType())
                && !"PHYSICAL_VIEW".equals(asset.assetType())) {
            throw new QualityRunException("asset type is not queryable: " + asset.assetType());
        }
        if (!asset.enabled()) {
            throw new QualityRunException("asset is disabled: " + asset.id());
        }
        if (!asset.active()) {
            throw new QualityRunException("asset is not active: " + asset.id());
        }
        if (asset.sourceId() == null
                || isBlank(asset.schemaName())
                || isBlank(asset.physicalName())) {
            throw new QualityRunException(
                    "asset is not a physical relation: " + asset.id());
        }
        DataSourceConnection source = connectionResolver.resolve(asset.sourceId());
        String sourceType = source.sourceType();
        if (!QualitySqlSupport.isSupportedType(sourceType)) {
            throw new QualityRunException("unsupported data source type: " + sourceType);
        }
        String qualified = QualitySqlSupport.qualifiedTable(
                sourceType, asset.schemaName(), asset.physicalName());
        QualityRepository.ColumnRow column = null;
        if (type == QualityRuleType.ROW_COUNT) {
            if (rule.columnId() != null) {
                throw new QualityRunException("columnId must be null for ROW_COUNT rules");
            }
        } else {
            UUID columnId = rule.columnId();
            if (columnId == null) {
                throw new QualityRunException("columnId is required for " + type + " rules");
            }
            column = qualityRepository.findColumn(columnId)
                    .orElseThrow(() -> new QualityRunException("column not found: " + columnId));
            if (!column.assetId().equals(rule.assetId())) {
                throw new QualityRunException("column does not belong to asset: " + columnId);
            }
            if (!column.active()) {
                throw new QualityRunException("column is inactive: " + columnId);
            }
        }
        String columnName = column == null
                ? null
                : (isBlank(column.physicalName()) ? column.name() : column.physicalName());
        if (type != QualityRuleType.ROW_COUNT && isBlank(columnName)) {
            throw new QualityRunException("column has no physical name: " + rule.columnId());
        }
        String quotedColumn = columnName == null
                ? null
                : QualitySqlSupport.quote(sourceType, columnName);
        JsonNode params = parseParams(rule.params());
        return switch (type) {
            case NOT_NULL -> evaluateNotNull(source, qualified, quotedColumn);
            case UNIQUE -> evaluateUnique(source, qualified, quotedColumn);
            case REGEX -> evaluateRegex(source, sourceType, qualified, quotedColumn, params);
            case RANGE -> evaluateRange(source, qualified, quotedColumn, params);
            case ROW_COUNT -> evaluateRowCount(source, qualified, params);
        };
    }

    private RuleOutcome evaluateNotNull(
            DataSourceConnection source, String qualified, String column) {
        long nullCount = asLong(querySingleRow(
                source,
                "SELECT COUNT(*) FROM " + qualified + " WHERE " + column + " IS NULL")[0]);
        Map<String, Object> metrics = metrics("nullCount", nullCount);
        return nullCount == 0
                ? pass(metrics, "no null values")
                : fail(metrics, "null values found: " + nullCount);
    }

    private RuleOutcome evaluateUnique(
            DataSourceConnection source, String qualified, String column) {
        String sql = "SELECT COUNT(*) AS duplicate_groups, COALESCE(SUM(cnt), 0) AS duplicate_rows"
                + " FROM (SELECT COUNT(*) AS cnt FROM " + qualified
                + " WHERE " + column + " IS NOT NULL GROUP BY " + column
                + " HAVING COUNT(*) > 1) d";
        Object[] row = querySingleRow(source, sql);
        long duplicateGroups = asLong(row[0]);
        long duplicateRows = asLong(row[1]);
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("duplicateGroups", duplicateGroups);
        metrics.put("duplicateRows", duplicateRows);
        return duplicateGroups == 0
                ? pass(metrics, "no duplicate values")
                : fail(metrics, "duplicate groups: " + duplicateGroups
                        + ", duplicate rows: " + duplicateRows);
    }

    private RuleOutcome evaluateRegex(
            DataSourceConnection source,
            String sourceType,
            String qualified,
            String column,
            JsonNode params) {
        String pattern = textParam(params, "pattern");
        if (pattern == null || pattern.isBlank()) {
            throw new QualityRunException("REGEX rule requires params.pattern");
        }
        String expression = QualitySqlSupport.POSTGRESQL.equals(sourceType)
                ? "CAST(" + column + " AS TEXT) ~ ?"
                : "CAST(" + column + " AS CHAR) REGEXP ?";
        long unmatchedCount = asLong(querySingleRow(
                source,
                "SELECT COUNT(*) FROM " + qualified + " WHERE " + column
                        + " IS NOT NULL AND NOT (" + expression + ")",
                pattern)[0]);
        Map<String, Object> metrics = metrics("unmatchedCount", unmatchedCount);
        return unmatchedCount == 0
                ? pass(metrics, "all non-null values match the pattern")
                : fail(metrics, "unmatched values: " + unmatchedCount);
    }

    private RuleOutcome evaluateRange(
            DataSourceConnection source, String qualified, String column, JsonNode params) {
        BigDecimal min = decimalParam(params, "min");
        BigDecimal max = decimalParam(params, "max");
        if (min == null && max == null) {
            throw new QualityRunException("RANGE rule requires params.min and/or params.max");
        }
        if (min != null && max != null && min.compareTo(max) > 0) {
            throw new QualityRunException("RANGE params.min must not be greater than params.max");
        }
        List<String> conditions = new ArrayList<>();
        List<Object> binds = new ArrayList<>();
        if (min != null) {
            conditions.add(column + " < ?");
            binds.add(min);
        }
        if (max != null) {
            conditions.add(column + " > ?");
            binds.add(max);
        }
        String sql = "SELECT COUNT(*) FROM " + qualified + " WHERE " + column
                + " IS NOT NULL AND (" + String.join(" OR ", conditions) + ")";
        long outOfRangeCount = asLong(querySingleRow(source, sql, binds.toArray())[0]);
        Map<String, Object> metrics = metrics("outOfRangeCount", outOfRangeCount);
        return outOfRangeCount == 0
                ? pass(metrics, "all non-null values are within range")
                : fail(metrics, "out-of-range values: " + outOfRangeCount);
    }

    private RuleOutcome evaluateRowCount(
            DataSourceConnection source, String qualified, JsonNode params) {
        BigDecimal min = firstDecimal(params, "minRows", "min");
        BigDecimal max = firstDecimal(params, "maxRows", "max");
        if (min == null && max == null) {
            throw new QualityRunException(
                    "ROW_COUNT rule requires params.min and/or params.max"
                            + " (minRows/maxRows are accepted aliases)");
        }
        if ((min != null && min.signum() < 0) || (max != null && max.signum() < 0)) {
            throw new QualityRunException("ROW_COUNT thresholds must not be negative");
        }
        if (min != null && max != null && min.compareTo(max) > 0) {
            throw new QualityRunException(
                    "ROW_COUNT params.min must not be greater than params.max");
        }
        long rowCount = asLong(querySingleRow(source, "SELECT COUNT(*) FROM " + qualified)[0]);
        BigDecimal value = BigDecimal.valueOf(rowCount);
        boolean ok = (min == null || value.compareTo(min) >= 0)
                && (max == null || value.compareTo(max) <= 0);
        Map<String, Object> metrics = metrics("rowCount", rowCount);
        return ok
                ? pass(metrics, "row count " + rowCount + " within thresholds")
                : fail(metrics, "row count " + rowCount + " outside thresholds");
    }

    private Object[] querySingleRow(DataSourceConnection source, String sql, Object... binds) {
        DriverManager.setLoginTimeout(LOGIN_TIMEOUT_SECONDS);
        try (Connection connection = DriverManager.getConnection(
                        source.jdbcUrl(), source.username(), source.password())) {
            try {
                connection.setReadOnly(true);
            } catch (SQLException ignored) {
                // read-only is a hint for some drivers; the SQL is a SELECT
            }
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                for (int index = 0; index < binds.length; index++) {
                    Object bind = binds[index];
                    if (bind instanceof BigDecimal decimal) {
                        statement.setBigDecimal(index + 1, decimal);
                    } else if (bind == null) {
                        statement.setObject(index + 1, null);
                    } else {
                        statement.setObject(index + 1, bind);
                    }
                }
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) {
                        throw new QualityRunException("quality aggregate query returned no row");
                    }
                    int count = resultSet.getMetaData().getColumnCount();
                    Object[] values = new Object[count];
                    for (int index = 0; index < count; index++) {
                        values[index] = resultSet.getObject(index + 1);
                    }
                    return values;
                }
            }
        } catch (SQLException exception) {
            throw new QualityRunException(
                    "database operation failed (SQLState=" + exception.getSQLState() + ")",
                    exception);
        }
    }

    private void finishAndAudit(
            TaskContext context,
            UUID runId,
            String taskCode,
            UUID assetId,
            String ruleIdsJson,
            String status,
            int ruleCount,
            int passed,
            int failed,
            int errors,
            String message,
            Instant startedAt) {
        boolean audited = recordAudit(context, runId, taskCode, status, ruleCount, passed, failed, errors);
        checkRunRepository.finish(
                runId,
                taskCode,
                assetId,
                ruleIdsJson,
                status,
                ruleCount,
                passed,
                failed,
                errors,
                audited ? message : withAuditPending(message),
                startedAt,
                Instant.now());
    }

    /**
     * @return whether the audit event was persisted. On failure an ERROR line
     *         is written to the task log and the caller appends
     *         {@link #AUDIT_PENDING_MESSAGE} to the batch message; the data
     *         status is never rewritten just because auditing failed.
     */
    private boolean recordAudit(
            TaskContext context,
            UUID runId,
            String taskCode,
            String status,
            int ruleCount,
            int passed,
            int failed,
            int errors) {
        try {
            auditService.record(new AuditEvent(
                    truncate("scheduler:" + taskCode, MAX_ACTOR_LENGTH),
                    "GOV_QUALITY_CHECK_RUN",
                    "quality_check_run",
                    runId.toString(),
                    "SUCCEEDED".equals(status) ? AuditResult.SUCCESS : AuditResult.FAILED,
                    null,
                    null,
                    truncate("status=" + status
                            + "; rules=" + ruleCount
                            + "; passed=" + passed
                            + "; failed=" + failed
                            + "; errors=" + errors, MAX_DETAIL_LENGTH)));
            return true;
        } catch (RuntimeException exception) {
            // Only the exception class is logged: driver/DB messages may embed
            // values. TaskContext ERROR logs are persisted in sched_task_run_log.
            context.logger().error("quality check audit recording failed; audit pending; runId=" + runId
                    + "; status=" + status + "; errorType=" + exception.getClass().getSimpleName());
            return false;
        }
    }

    private static String withAuditPending(String message) {
        if (message == null || message.isBlank()) {
            return AUDIT_PENDING_MESSAGE;
        }
        return truncate(message + " | " + AUDIT_PENDING_MESSAGE, MAX_ERROR_LENGTH);
    }

    private Map<String, Object> metrics(Object... keyValues) {
        Map<String, Object> metrics = new LinkedHashMap<>();
        for (int index = 0; index + 1 < keyValues.length; index += 2) {
            metrics.put(String.valueOf(keyValues[index]), keyValues[index + 1]);
        }
        return metrics;
    }

    private RuleOutcome pass(Map<String, Object> metrics, String message) {
        return new RuleOutcome("PASSED", true, metricsJson(metrics), message);
    }

    private RuleOutcome fail(Map<String, Object> metrics, String message) {
        return new RuleOutcome("FAILED", false, metricsJson(metrics), message);
    }

    private String metricsJson(Map<String, Object> metrics) {
        try {
            return objectMapper.writeValueAsString(metrics);
        } catch (JacksonException exception) {
            throw new IllegalStateException("failed to serialize quality metrics");
        }
    }

    private String writeIds(List<Long> ids) {
        try {
            return objectMapper.writeValueAsString(ids);
        } catch (JacksonException exception) {
            throw new IllegalStateException("failed to serialize rule ids");
        }
    }

    private JsonNode parseParams(String raw) {
        if (raw == null || raw.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode node = objectMapper.readTree(raw);
            if (node == null || !node.isObject()) {
                throw new QualityRunException("rule params must be a JSON object");
            }
            return node;
        } catch (JacksonException exception) {
            throw new QualityRunException("rule params are not valid JSON");
        }
    }

    private static String textParam(JsonNode params, String name) {
        JsonNode node = params.get(name);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw new QualityRunException("params." + name + " must be a string");
        }
        return node.asString();
    }

    private static BigDecimal decimalParam(JsonNode params, String name) {
        JsonNode node = params.get(name);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        if (node.isString()) {
            String text = node.asString().trim();
            if (text.isEmpty()) {
                return null;
            }
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException exception) {
                throw new QualityRunException("params." + name + " must be a number");
            }
        }
        throw new QualityRunException("params." + name + " must be a number");
    }

    private static BigDecimal firstDecimal(JsonNode params, String... names) {
        for (String name : names) {
            BigDecimal value = decimalParam(params, name);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static long asLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException exception) {
            throw new QualityRunException("unexpected aggregate result type");
        }
    }

    private static List<Long> parseRuleIds(Map<String, Object> params) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        Object single = params.get("ruleId");
        if (single != null) {
            ids.add(parsePositiveLong(single, "params.ruleId"));
        }
        Object multiple = params.get("ruleIds");
        if (multiple != null) {
            if (!(multiple instanceof List<?> list)) {
                throw new IllegalArgumentException("params.ruleIds must be an array");
            }
            for (Object item : list) {
                ids.add(parsePositiveLong(item, "params.ruleIds[]"));
            }
        }
        return new ArrayList<>(ids);
    }

    private static long parsePositiveLong(Object raw, String field) {
        if (raw instanceof Number number) {
            long value = number.longValue();
            if (value > 0 && number.doubleValue() == value) {
                return value;
            }
        } else if (raw instanceof String text) {
            try {
                long value = Long.parseLong(text.trim());
                if (value > 0) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        throw new IllegalArgumentException(field + " must be a positive number");
    }

    private static UUID parseUuid(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof UUID uuid) {
            return uuid;
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return UUID.fromString(text.trim());
            } catch (IllegalArgumentException ignored) {
                // fall through
            }
        }
        throw new IllegalArgumentException("params.assetId must be a UUID");
    }

    private static boolean stopped(TaskContext context) {
        return context.isCancelled() || context.isTimedOut() || Thread.currentThread().isInterrupted();
    }

    private static String sanitize(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof QualityRunException runException) {
                return runException.getMessage();
            }
            current = current.getCause();
        }
        SQLException sqlException = null;
        current = error;
        while (current != null) {
            if (current instanceof SQLException sql) {
                sqlException = sql;
                break;
            }
            current = current.getCause();
        }
        if (sqlException != null) {
            String state = sqlException.getSQLState();
            return "database operation failed"
                    + (state == null || state.isBlank() ? "" : " (SQLState=" + state + ")");
        }
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            message = error.getClass().getSimpleName();
        }
        message = message
                .replaceAll("'(?:[^']|'')*'", "'***'")
                .replaceAll("\"(?:[^\"]|\"\")*\"", "\"***\"");
        return message;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private record RuleOutcome(String status, boolean passed, String metricsJson, String message) {
    }

    private static final class QualityRunException extends RuntimeException {

        private QualityRunException(String message) {
            super(message);
        }

        private QualityRunException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final class RunStoppedException extends RuntimeException {

        private final boolean timedOut;

        private RunStoppedException(boolean timedOut) {
            super(timedOut ? "quality check timed out" : "quality check cancelled");
            this.timedOut = timedOut;
        }

        private boolean timedOut() {
            return timedOut;
        }
    }
}
