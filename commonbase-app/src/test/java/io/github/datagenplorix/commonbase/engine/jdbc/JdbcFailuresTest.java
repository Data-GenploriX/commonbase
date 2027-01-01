package io.github.datagenplorix.commonbase.engine.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;

/**
 * Driver failures must never copy raw driver text into the top-level engine
 * exception: type-conversion errors can quote stored values (including values of
 * MASKed columns), connection errors can echo credentials and SQL errors can
 * contain SQL text. The generalized message keeps the SQLState and the driver
 * exception class name; the cause chain is sanitized by {@link QueryException}.
 */
class JdbcFailuresTest {

    private static final String SECRET = "masked-column-value-13800138000";

    @Test
    void executionFailureGeneralizesDriverMessageButKeepsSqlStateAndExceptionType() {
        SQLException raw = new SQLException(
                "invalid input syntax for type integer: \"" + SECRET + "\"", "22P02");

        QueryException mapped = JdbcFailures.map("q-1", raw, false, false);

        assertThat(mapped.code()).isEqualTo(QueryError.EXECUTION_FAILED);
        assertThat(mapped.sqlState()).isEqualTo("22P02");
        assertThat(mapped.queryId()).isEqualTo("q-1");
        assertThat(mapped.getMessage())
                .doesNotContain(SECRET)
                .doesNotContain("invalid input syntax")
                .contains("query execution failed")
                .contains("java.sql.SQLException")
                .contains("22P02");
        Throwable cause = mapped.getCause();
        assertThat(cause).isNotNull();
        assertThat(cause).isNotInstanceOf(SQLException.class);
        assertThat(cause.getMessage())
                .doesNotContain(SECRET)
                .contains("java.sql.SQLException");
        assertThat(cause.getCause()).isNull();
    }

    @Test
    void timeoutConnectionAndCancellationFailuresUseGeneralizedMessages() {
        QueryException statementTimeout = JdbcFailures.map(
                "q-timeout", new SQLException("canceling statement due to statement timeout: " + SECRET, "57014"),
                false, false);
        assertThat(statementTimeout.code()).isEqualTo(QueryError.TIMEOUT);
        assertThat(statementTimeout.sqlState()).isEqualTo("57014");
        assertThat(statementTimeout.getMessage())
                .doesNotContain(SECRET)
                .contains("query timed out")
                .contains("java.sql.SQLException")
                .contains("57014");

        QueryException timeoutException = JdbcFailures.map(
                "q-sqltimeout", new SQLTimeoutException("timed out after " + SECRET), false, false);
        assertThat(timeoutException.code()).isEqualTo(QueryError.TIMEOUT);
        assertThat(timeoutException.getMessage())
                .doesNotContain(SECRET)
                .contains("query timed out")
                .contains("java.sql.SQLTimeoutException");

        QueryException interrupted = JdbcFailures.map(
                "q-interrupted", new SQLException("query execution was interrupted: " + SECRET, "HY008"),
                false, false);
        assertThat(interrupted.code()).isEqualTo(QueryError.TIMEOUT);
        assertThat(interrupted.getMessage()).doesNotContain(SECRET);

        SQLNonTransientConnectionException connection = new SQLNonTransientConnectionException(
                "connection refused for password=hunter2 and " + SECRET, "08001");
        QueryException connectionFailure = JdbcFailures.map("q-connection", connection, false, false);
        assertThat(connectionFailure.code()).isEqualTo(QueryError.CONNECTION_FAILED);
        assertThat(connectionFailure.sqlState()).isEqualTo("08001");
        assertThat(connectionFailure.getMessage())
                .doesNotContain(SECRET)
                .doesNotContain("hunter2")
                .contains("could not connect to data source")
                .contains("java.sql.SQLNonTransientConnectionException")
                .contains("08001");

        QueryException transientFailure = JdbcFailures.map(
                "q-transient", new SQLTransientConnectionException("timed out connecting " + SECRET, "08001"),
                false, false);
        // 08xxx connection failures are reported as connection failures, not as
        // statement timeouts, even when the driver text mentions a timeout.
        assertThat(transientFailure.code()).isEqualTo(QueryError.CONNECTION_FAILED);
        assertThat(transientFailure.getMessage()).doesNotContain(SECRET);

        QueryException cancelled = JdbcFailures.map(
                "q-cancel", new SQLException("cancelled by user " + SECRET, "57014"), true, false);
        assertThat(cancelled.code()).isEqualTo(QueryError.CANCELLED);
        assertThat(cancelled.getMessage()).doesNotContain(SECRET);

        QueryException cancelledByTimeout = JdbcFailures.map(
                "q-watchdog", new SQLException("cancelled by user " + SECRET, "57014"), true, true);
        assertThat(cancelledByTimeout.code()).isEqualTo(QueryError.TIMEOUT);
        assertThat(cancelledByTimeout.getMessage()).doesNotContain(SECRET);
    }

    @Test
    void missingDriverKeepsTheJdbcDriverHintWithoutLeakingTheUrlOrCredentials() {
        SQLException raw = new SQLException(
                "No suitable driver found for jdbc:postgresql://db/app?user=engine-user&password=hunter2 "
                        + SECRET,
                "08001");

        QueryException mapped = JdbcFailures.map("q-driver", raw, false, false);

        assertThat(mapped.code()).isEqualTo(QueryError.DRIVER_UNAVAILABLE);
        assertThat(mapped.sqlState()).isEqualTo("08001");
        assertThat(mapped.getMessage())
                .doesNotContain(SECRET)
                .doesNotContain("hunter2")
                .doesNotContain("jdbc:postgresql://")
                .containsIgnoringCase("JDBC driver")
                .contains("java.sql.SQLException")
                .contains("08001");
    }

    @Test
    void nonSqlFailuresAndAlreadyMappedFailuresAreHandledSafely() {
        QueryException runtimeFailure = JdbcFailures.map(
                "q-runtime", new IllegalStateException("driver bug with " + SECRET), false, false);
        assertThat(runtimeFailure.code()).isEqualTo(QueryError.EXECUTION_FAILED);
        assertThat(runtimeFailure.sqlState()).isNull();
        assertThat(runtimeFailure.getMessage())
                .doesNotContain(SECRET)
                .contains("java.lang.IllegalStateException");
        assertThat(runtimeFailure.getCause()).isNotNull();
        assertThat(runtimeFailure.getCause().getCause()).isNull();

        QueryException nullFailure = JdbcFailures.map("q-null", null, false, false);
        assertThat(nullFailure.code()).isEqualTo(QueryError.EXECUTION_FAILED);
        assertThat(nullFailure.getMessage()).contains("unknown");

        QueryException original = new QueryException(QueryError.INVALID_SQL, "rejected");
        assertThat(JdbcFailures.map("q-original", original, false, false)).isSameAs(original);
    }
}
