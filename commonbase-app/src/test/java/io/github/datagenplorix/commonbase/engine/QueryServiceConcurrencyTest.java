package io.github.datagenplorix.commonbase.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.sql.Types;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
 * Concurrency guard for {@link QueryService}: when several callers invoke
 * {@code awaitResult()} on the same handle, exactly one masking/auditing wrapper
 * is created and published. A caller that loses that race must reuse the
 * published wrapper and must never close the shared underlying row stream.
 */
class QueryServiceConcurrencyTest {

    private static final QueryRequest REQUEST = QueryRequest.builder()
            .dataSourceId(1L)
            .sql("select value from sample")
            .build();

    @Test
    void concurrentAwaitResultPublishesOneWrapperWithoutClosingTheSharedStream() throws Exception {
        RendezvousEngine engine = new RendezvousEngine();
        RecordingAuditService audit = new RecordingAuditService();
        QueryService service = service(engine, audit);
        QueryHandle handle = service.execute(
                REQUEST,
                new QuerySecurityContext("engine-user", QueryAction.QUERY),
                AuditContext.of("engine-user", false));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<QueryResult> firstCaller = executor.submit(handle::awaitResult);
            Future<QueryResult> secondCaller = executor.submit(handle::awaitResult);

            QueryResult firstResult = firstCaller.get(10, TimeUnit.SECONDS);
            QueryResult secondResult = secondCaller.get(10, TimeUnit.SECONDS);

            assertThat(secondResult)
                    .as("every concurrent caller receives the same published wrapper")
                    .isSameAs(firstResult);
            assertThat(engine.rows.isClosed())
                    .as("the losing awaitResult must not close the shared underlying stream")
                    .isFalse();
            assertThat(engine.rows.closeCalls()).isZero();
            assertThat(audit.events).isEmpty();

            // The winning wrapper still reads the shared stream and releases it
            // exactly when the result is exhausted.
            RowStream rows = firstResult.rows();
            assertThat(rows.next()).containsExactly("still-readable");
            assertThat(rows.next()).isNull();
            assertThat(engine.rows.isClosed()).isTrue();
            assertThat(audit.events).hasSize(1);
            AuditEvent event = audit.events.get(0);
            assertThat(event.action()).isEqualTo("QUERY");
            assertThat(event.result()).isEqualTo(AuditResult.SUCCESS);
            assertThat(event.detail()).contains("completed=true").contains("rows=1");
        } finally {
            executor.shutdownNow();
            handle.close();
        }
    }

    private QueryService service(QueryEngine engine, AuditService auditService) {
        DataSourceConnectionResolver resolver = dataSourceId -> new DataSourceConnection(
                dataSourceId, "concurrency-test", "POSTGRESQL",
                "jdbc:postgresql://db:5432/app", "engine-user", "engine-password");
        return new QueryService(
                resolver,
                new QueryEngineRegistry(List.of(engine)),
                mock(PermissionEvaluator.class),
                new MaskingStrategies(List.of()),
                auditService,
                new QueryProperties());
    }

    /**
     * Engine whose handle returns the same {@link QueryResult} to every caller
     * and waits until two callers are inside {@code awaitResult()}. This forces
     * both service callers past the fast-path field check before either can
     * publish the wrapper, making the race deterministic.
     */
    private static final class RendezvousEngine implements QueryEngine {

        private final TrackingRowStream rows = new TrackingRowStream(new Object[] {"still-readable"});
        private final RendezvousHandle handle = new RendezvousHandle("query-concurrency", rows);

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
                    false,
                    false,
                    true,
                    true);
        }

        @Override
        public QueryHandle execute(QueryExecutionRequest request) {
            return handle;
        }
    }

    private static final class RendezvousHandle implements QueryHandle {

        private final String queryId;
        private final QueryResult result;
        private final CountDownLatch bothAwaiting = new CountDownLatch(2);

        private RendezvousHandle(String queryId, TrackingRowStream rows) {
            this.queryId = queryId;
            this.result = new QueryResult(
                    List.of(new ResultColumn("value", "varchar", Types.VARCHAR, false)), rows);
        }

        @Override
        public String queryId() {
            return queryId;
        }

        @Override
        public QueryResult awaitResult() {
            bothAwaiting.countDown();
            try {
                if (!bothAwaiting.await(5, TimeUnit.SECONDS)) {
                    throw new QueryException(
                            QueryError.EXECUTION_FAILED, "concurrent await rendezvous timed out");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new QueryException(QueryError.CANCELLED, "await interrupted", exception);
            }
            return result;
        }

        @Override
        public QueryResult result() {
            return awaitResult();
        }

        @Override
        public boolean isDone() {
            return true;
        }

        @Override
        public void cancel() {
            result.close();
        }

        @Override
        public void close() {
            result.close();
        }
    }

    /**
     * One-row shared stream that records every close attempt. Closing is
     * idempotent for {@code isClosed()} but every invocation is counted so a
     * spurious close by a losing caller is observable.
     */
    private static final class TrackingRowStream implements RowStream {

        private final Object[] row;
        private final AtomicInteger position = new AtomicInteger();
        private final AtomicInteger closeCalls = new AtomicInteger();
        private volatile boolean closed;

        private TrackingRowStream(Object[] row) {
            this.row = row;
        }

        @Override
        public Object[] next() {
            if (closed) {
                return null;
            }
            return position.getAndIncrement() == 0 ? row : null;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public void close() {
            closeCalls.incrementAndGet();
            closed = true;
        }

        private int closeCalls() {
            return closeCalls.get();
        }
    }

    private static final class RecordingAuditService implements AuditService {

        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void record(AuditEvent event) {
            events.add(event);
        }
    }
}
