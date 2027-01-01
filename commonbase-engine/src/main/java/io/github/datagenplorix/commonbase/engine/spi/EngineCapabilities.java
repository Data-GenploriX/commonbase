package io.github.datagenplorix.commonbase.engine.spi;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

import io.github.datagenplorix.commonbase.engine.sql.SqlDialect;
import io.github.datagenplorix.commonbase.engine.sql.SqlStatementKind;

/**
 * Capabilities advertised by a {@link QueryEngine} adapter. Statement families
 * are validated against {@link #allowedStatements()} with the lexical rules of
 * {@link #dialect()}; the remaining flags document what the adapter actually
 * guarantees, so callers (and tests) never rely on a capability the engine does
 * not back:
 *
 * <ul>
 *   <li>{@code parameterBinding}: positional JDBC parameters are bound through
 *       {@link java.sql.PreparedStatement}.</li>
 *   <li>{@code streaming}: rows are fetched in batches using the configured
 *       fetch size and are not buffered in full by the adapter/driver.
 *       PostgreSQL and MySQL advertise this; the Hive, Spark Thrift and Impala
 *       adapters declare {@code false} because the deployment-provided driver
 *       may buffer the whole result even when {@code setFetchSize} is called.
 *       The row limit is always enforced row-by-row by the engine.</li>
 *   <li>{@code cancellation}: {@code Statement.cancel()} is expected to stop
 *       the statement on the server. PostgreSQL and MySQL advertise this; the
 *       big data adapters declare {@code false} because cancellation is only
 *       attempted best effort on those drivers.</li>
 *   <li>{@code queryTimeout}: the engine enforces the timeout. The adapter
 *       calls {@code Statement.setQueryTimeout} when the driver supports it and
 *       the engine watchdog cancels the handle when the timeout elapses, so
 *       all adapters advertise this.</li>
 * </ul>
 *
 * @param dialect           lexical rules used by the read-only SQL guard
 * @param jdbcUrlPrefix     lowercase JDBC URL prefix accepted by the adapter
 * @param allowedStatements read-only statement families the adapter accepts
 */
public record EngineCapabilities(
        SqlDialect dialect,
        String jdbcUrlPrefix,
        Set<SqlStatementKind> allowedStatements,
        boolean parameterBinding,
        boolean streaming,
        boolean cancellation,
        boolean queryTimeout) {

    public EngineCapabilities {
        if (dialect == null) {
            throw new IllegalArgumentException("dialect must not be null");
        }
        if (jdbcUrlPrefix == null || jdbcUrlPrefix.isBlank()) {
            throw new IllegalArgumentException("jdbcUrlPrefix must not be blank");
        }
        if (allowedStatements == null || allowedStatements.isEmpty()) {
            throw new IllegalArgumentException("allowedStatements must not be empty");
        }
        allowedStatements = Collections.unmodifiableSet(EnumSet.copyOf(allowedStatements));
    }

    public boolean allows(SqlStatementKind kind) {
        return kind != null && allowedStatements.contains(kind);
    }
}
