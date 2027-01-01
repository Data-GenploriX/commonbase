package io.github.datagenplorix.commonbase.analytics.query;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.engine.QueryAction;
import io.github.datagenplorix.commonbase.engine.QueryColumnBinding;
import io.github.datagenplorix.commonbase.engine.QueryHandle;
import io.github.datagenplorix.commonbase.engine.QueryProperties;
import io.github.datagenplorix.commonbase.engine.QueryRequest;
import io.github.datagenplorix.commonbase.engine.QueryResult;
import io.github.datagenplorix.commonbase.engine.QuerySecurityContext;
import io.github.datagenplorix.commonbase.engine.QueryService;
import io.github.datagenplorix.commonbase.engine.ResultColumn;
import io.github.datagenplorix.commonbase.engine.RowStream;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Shared execution base for controlled analytics queries. The dataset query
 * endpoint and the cube query endpoint both build SQL + column bindings and
 * hand them to this executor, which is the only place that talks to the Phase
 * 5 engine:
 *
 * <ul>
 *   <li>{@link #execute} runs {@code QueryService.execute} with action QUERY,
 *       reads the masked row stream and reports {@code truncated};</li>
 *   <li>{@link #exportCsv} runs {@code QueryService.exportCsv} with action
 *       EXPORT so the export policy is evaluated independently of QUERY.</li>
 * </ul>
 *
 * <p>No permission evaluation, masking or auditing happens here: the engine
 * owns it. Callers must pass complete bindings for every governance column
 * referenced by the SQL.</p>
 */
@Service
public class QueryPageExecutor {

    private final QueryService queryService;
    private final QueryProperties properties;

    /**
     * Compatibility constructor for direct construction; uses the engine
     * defaults (maxRows=1000). Spring uses the two-argument constructor.
     */
    public QueryPageExecutor(QueryService queryService) {
        this(queryService, new QueryProperties());
    }

    @Autowired
    public QueryPageExecutor(QueryService queryService, QueryProperties properties) {
        this.queryService = queryService;
        if (properties == null) {
            throw new IllegalArgumentException("properties must not be null");
        }
        this.properties = properties;
    }

    /**
     * Executes one page. {@code maxRows=size} lets the engine report
     * {@code truncated=true} exactly when the page is full and more rows exist.
     */
    public QueryPageResult execute(
            long dataSourceId,
            String sql,
            List<Object> parameters,
            List<QueryColumnBinding> bindings,
            int page,
            int size,
            String username,
            AuditContext auditContext) {
        if (page < 1) {
            throw new BadRequestException("page must be greater than or equal to 1");
        }
        if (size < 1) {
            throw new BadRequestException("size must be greater than or equal to 1");
        }
        // The engine caps any requested maxRows at its configured maximum.
        // Asking for a page larger than that would silently return a short
        // page (and a misleading truncated=true), so reject it explicitly.
        if (size > properties.getMaxRows()) {
            throw new BadRequestException(
                    "size must not exceed the engine max rows (" + properties.getMaxRows() + ")");
        }
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(dataSourceId)
                .sql(sql)
                .parameters(parameters)
                .maxRows(size)
                .columnBindings(bindings)
                .build();
        QuerySecurityContext security = new QuerySecurityContext(username, QueryAction.QUERY);
        List<QueryColumnView> columns = new ArrayList<>();
        List<List<Object>> rows = new ArrayList<>();
        boolean truncated = false;
        try (QueryHandle handle = queryService.execute(request, security, auditContext)) {
            QueryResult result = handle.awaitResult();
            for (ResultColumn column : result.columns()) {
                columns.add(new QueryColumnView(
                        column.name(), column.typeName(), column.jdbcType(), column.masked()));
            }
            try (RowStream stream = result.rows()) {
                Object[] row;
                while ((row = stream.next()) != null) {
                    rows.add(Arrays.asList(row));
                }
                truncated = stream.truncated();
            }
        }
        return new QueryPageResult(columns, rows, page, size, truncated);
    }

    /**
     * Streams a CSV export through the engine: action is forced to EXPORT,
     * masking and CSV formula neutralization are applied and the export is
     * audited by the engine. The caller owns the output stream.
     */
    public void exportCsv(
            long dataSourceId,
            String sql,
            List<Object> parameters,
            List<QueryColumnBinding> bindings,
            String username,
            AuditContext auditContext,
            OutputStream output) {
        QueryRequest request = QueryRequest.builder()
                .dataSourceId(dataSourceId)
                .sql(sql)
                .parameters(parameters)
                .columnBindings(bindings)
                .build();
        QuerySecurityContext security = new QuerySecurityContext(username, QueryAction.EXPORT);
        queryService.exportCsv(request, security, auditContext, output);
    }
}
