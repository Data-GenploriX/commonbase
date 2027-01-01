package io.github.datagenplorix.commonbase.governance.metadata;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * PostgreSQL session-level advisory lock helper used to serialize metadata
 * syncs of one data source.
 *
 * <p>The session {@code lock_timeout} used for acquisition is set by
 * {@link #acquire} and must always be restored by {@link #resetTimeout} in a
 * finally block, even when acquisition failed. When an acquired lock cannot be
 * released the caller must {@link #discard} the connection so a pooled
 * connection is never returned with a leaked session lock.</p>
 */
final class AdvisorySyncLock {

    private final int timeoutSeconds;

    AdvisorySyncLock(int timeoutSeconds) {
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds must be positive");
        }
        this.timeoutSeconds = timeoutSeconds;
    }

    int timeoutSeconds() {
        return timeoutSeconds;
    }

    /**
     * Sets the session lock timeout and blocks until the advisory lock is
     * acquired or the lock timeout expires.
     */
    void acquire(Connection connection, long key) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(timeoutSeconds + 5);
            statement.execute("set lock_timeout = '" + timeoutSeconds + "s'");
        }
        try (PreparedStatement lock = connection.prepareStatement("select pg_advisory_lock(?)")) {
            lock.setQueryTimeout(timeoutSeconds + 5);
            lock.setLong(1, key);
            lock.execute();
        }
    }

    /**
     * Releases the advisory lock. Fails when this session does not hold the
     * lock so the caller can discard a possibly poisoned connection.
     */
    void unlock(Connection connection, long key) throws SQLException {
        try (PreparedStatement unlock = connection.prepareStatement("select pg_advisory_unlock(?)")) {
            unlock.setQueryTimeout(timeoutSeconds + 5);
            unlock.setLong(1, key);
            try (ResultSet resultSet = unlock.executeQuery()) {
                if (!resultSet.next() || !resultSet.getBoolean(1)) {
                    throw new SQLException("advisory lock was not held by this session");
                }
            }
        }
    }

    /**
     * Restores the session lock timeout to the server default.
     */
    void resetTimeout(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("set lock_timeout = default");
        }
    }

    /**
     * Physically aborts a connection so it is not returned to the pool in a
     * dirty state. Falls back to close when abort is unsupported.
     */
    static void discard(Connection connection) {
        try {
            connection.abort(Runnable::run);
        } catch (Exception | LinkageError abortFailure) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // best effort
            }
        }
    }
}
