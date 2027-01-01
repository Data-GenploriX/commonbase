package io.github.datagenplorix.commonbase.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.engine.mask.MaskingStrategies;
import io.github.datagenplorix.commonbase.engine.spi.EngineCapabilities;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngine;
import io.github.datagenplorix.commonbase.engine.spi.QueryEngineRegistry;
import io.github.datagenplorix.commonbase.engine.spi.QueryExecutionRequest;
import io.github.datagenplorix.commonbase.engine.sql.SqlDialect;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementKind;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnectionResolver;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.policy.PermissionEvaluator;

/**
 * Service-level guards that do not need a database: finalization audits are
 * best effort on close (a failing audit store must never escape from
 * {@code close()}), the audit actor always equals the security username, and
 * exception causes are sanitized to the exception type only.
 */
class QueryServiceGuardTest {

    private static final QueryRequest REQUEST = QueryRequest.builder()
            .dataSourceId(1L)
            .sql("select value from sample")
            .build();

    @Test
    void closeDoesNotPropagateAuditFailure() {
        QueryService service = service(new FailingAuditService());
        QueryHandle handle = service.execute(
                REQUEST, new QuerySecurityContext("engine-user", QueryAction.QUERY),
                AuditContext.of("engine-user", false));
        handle.awaitResult();

        assertThatCode(handle::close).doesNotThrowAnyException();
    }

    @Test
    void consumingTheResultToTheEndDoesNotPropagateAuditFailure() {
        QueryService service = service(new FailingAuditService());
        QueryHandle handle = service.execute(
                REQUEST, new QuerySecurityContext("engine-user", QueryAction.QUERY),
                AuditContext.of("engine-user", false));

        QueryResult result = handle.awaitResult();
        RowStream rows = result.rows();
        assertThatCode(() -> {
            assertThat(rows.next()).isNotNull();
            assertThat(rows.next()).isNull();
        }).doesNotThrowAnyException();
        assertThatCode(handle::close).doesNotThrowAnyException();
    }

    @Test
    void auditActorAlwaysEqualsSecurityUsername() {
        RecordingAuditService recording = new RecordingAuditService();
        QueryService service = service(recording);
        QueryHandle handle = service.execute(
                REQUEST,
                new QuerySecurityContext("engine-user", QueryAction.QUERY),
                new AuditContext("someone-else", "10.0.0.9", "req-1", false));
        try {
            QueryResult result = handle.awaitResult();
            while (result.rows().next() != null) {
                // consume
            }
        } finally {
            handle.close();
        }

        assertThat(recording.events).hasSize(1);
        AuditEvent event = recording.events.get(0);
        assertThat(event.actor()).isEqualTo("engine-user");
        assertThat(event.action()).isEqualTo("QUERY");
        assertThat(event.resourceType()).isEqualTo("data_source");
        assertThat(event.resourceId()).isEqualTo("1");
        assertThat(event.result()).isEqualTo(AuditResult.SUCCESS);
        assertThat(event.requestId()).isEqualTo("req-1");
        assertThat(event.ip()).isEqualTo("10.0.0.9");
        assertThat(event.detail()).contains("completed=true").contains("truncated=false");
    }

    @Test
    void exceptionCauseIsSanitizedToTheExceptionType() {
        String secret = "secret-value-123";
        Throwable raw = new SQLException("invalid input syntax for type integer: \"" + secret + "\"", "22P02");
        QueryException exception = new QueryException(
                QueryError.EXECUTION_FAILED, "query execution failed", "22P02", "q-1", raw);

        assertThat(exception.getMessage()).doesNotContain(secret);
        assertThat(exception.sqlState()).isEqualTo("22P02");
        assertThat(exception.queryId()).isEqualTo("q-1");
        Throwable cause = exception.getCause();
        assertThat(cause).isNotNull();
        assertThat(cause).isNotInstanceOf(SQLException.class);
        assertThat(cause.getMessage()).doesNotContain(secret).contains("java.sql.SQLException");
        assertThat(cause.getCause()).isNull();
    }

    private QueryService service(AuditService auditService) {
        DataSourceConnectionResolver resolver = dataSourceId -> new DataSourceConnection(
                dataSourceId, "guard-test", "POSTGRESQL",
                "jdbc:postgresql://db:5432/app", "engine-user", "engine-password");
        QueryEngineRegistry registry = new QueryEngineRegistry(List.of(new StubEngine()));
        PermissionEvaluator evaluator = mock(PermissionEvaluator.class);
        return new QueryService(
                resolver,
                registry,
                evaluator,
                new MaskingStrategies(List.of()),
                auditService,
                new QueryProperties());
    }

    private static final class RecordingAuditService implements AuditService {

        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void record(AuditEvent event) {
            events.add(event);
        }
    }

    private static final class FailingAuditService implements AuditService {

        @Override
        public void record(AuditEvent event) {
            throw new IllegalStateException("audit store unavailable");
        }
    }

    private static final class StubEngine implements QueryEngine {

        @Override
        public String sourceType() {
            return "POSTGRESQL";
        }

        @Override
        public EngineCapabilities capabilities() {
            return new EngineCapabilities(
                    SqlDialect.POSTGRESQL,
                    "jdbc:postgresql://",
                    EnumSet.of(SqlStatementKind.SELECT),
                    true,
                    false,
                    true,
                    true);
        }

        @Override
        public QueryHandle execute(QueryExecutionRequest request) {
            return new StubHandle(request.queryId());
        }
    }

    private static final class StubHandle implements QueryHandle {

        private final String queryId;
        private final QueryResult result;

        private StubHandle(String queryId) {
            this.queryId = queryId;
            RowStream rows = new RowStream() {
                private boolean served;

                @Override
                public Object[] next() {
                    if (served) {
                        return null;
                    }
                    served = true;
                    return new Object[] {"value"};
                }

                @Override
                public boolean isClosed() {
                    return false;
                }

                @Override
                public void close() {
                    // no-op
                }
            };
            this.result = new QueryResult(
                    List.of(new ResultColumn("value", "varchar", Types.VARCHAR, false)), rows);
        }

        @Override
        public String queryId() {
            return queryId;
        }

        @Override
        public QueryResult awaitResult() {
            return result;
        }

        @Override
        public QueryResult result() {
            return result;
        }

        @Override
        public boolean isDone() {
            return true;
        }

        @Override
        public void cancel() {
            // no-op
        }

        @Override
        public void close() {
            result.close();
        }
    }
}
