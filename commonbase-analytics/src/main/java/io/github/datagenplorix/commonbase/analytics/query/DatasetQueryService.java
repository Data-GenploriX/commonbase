package io.github.datagenplorix.commonbase.analytics.query;

import java.io.OutputStream;
import java.util.UUID;

import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Dataset query/export service. It resolves the dataset (queryable gates), lets
 * {@link QueryPlanBuilder} generate SQL + bindings and executes exclusively via
 * {@link QueryPageExecutor} (Phase 5 {@code QueryService}). Permissions,
 * masking, CSV formatting and QUERY/EXPORT/POLICY_* audits are handled by the
 * engine; this service never evaluates permissions itself.
 */
@Service
public class DatasetQueryService {

    private final DatasetDefinitionLoader definitionLoader;
    private final QueryPlanBuilder planBuilder;
    private final QueryPageExecutor executor;

    public DatasetQueryService(
            DatasetDefinitionLoader definitionLoader,
            QueryPlanBuilder planBuilder,
            QueryPageExecutor executor) {
        this.definitionLoader = definitionLoader;
        this.planBuilder = planBuilder;
        this.executor = executor;
    }

    /**
     * Runs one page of a controlled dataset query with action QUERY.
     */
    public QueryPageResult query(
            UUID datasetId, DatasetQueryRequest request, String username, AuditContext auditContext) {
        if (datasetId == null) {
            throw new BadRequestException("dataset id is required");
        }
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        int page = request.page() == null ? 1 : request.page();
        int size = request.size() == null ? 50 : request.size();
        PageResult.requireValidPage(page, size);
        DatasetDefinition definition = definitionLoader.requireQueryable(datasetId);
        DatasetSqlPlan plan = planBuilder.buildDatasetQuery(
                definition, request.fields(), request.filters(), request.sort(), page, size, true);
        return executor.execute(
                definition.sourceId(),
                plan.sql(),
                plan.parameters(),
                plan.bindings(),
                page,
                size,
                username,
                auditContext);
    }

    /**
     * Streams a CSV export with action EXPORT. The caller owns the output
     * stream; the engine writes the UTF-8 header/rows and records the EXPORT
     * audit. No pagination is applied to exports.
     */
    public void exportCsv(
            UUID datasetId,
            DatasetQueryRequest request,
            String username,
            AuditContext auditContext,
            OutputStream output) {
        if (datasetId == null) {
            throw new BadRequestException("dataset id is required");
        }
        if (request == null) {
            throw new BadRequestException("request body is required");
        }
        if (output == null) {
            throw new BadRequestException("output stream is required");
        }
        DatasetDefinition definition = definitionLoader.requireQueryable(datasetId);
        DatasetSqlPlan plan = planBuilder.buildDatasetQuery(
                definition, request.fields(), request.filters(), request.sort(), 1, 1, false);
        executor.exportCsv(
                definition.sourceId(),
                plan.sql(),
                plan.parameters(),
                plan.bindings(),
                username,
                auditContext,
                output);
    }
}
