package io.github.datagenplorix.commonbase.governance.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.datagenplorix.commonbase.governance.source.GovernanceIntegrationTest;

/**
 * Exercises the advisory-lock helper against real PostgreSQL sessions: a lock
 * wait that times out must not leave {@code lock_timeout} or a session lock on
 * the contender connection, and releasing a lock the session does not hold
 * must fail so the service discards that connection.
 */
@GovernanceIntegrationTest
class AdvisorySyncLockIntegrationTest {

    @Autowired
    private javax.sql.DataSource dataSource;

    @Test
    void lockTimeoutResetsSessionTimeoutAndDoesNotLeakLocks() throws Exception {
        long key = nonZeroKey();
        AdvisorySyncLock holder = new AdvisorySyncLock(5);
        AdvisorySyncLock contender = new AdvisorySyncLock(1);
        try (Connection holderConnection = dataSource.getConnection();
                Connection contenderConnection = dataSource.getConnection()) {
            holder.acquire(holderConnection, key);

            long startedAt = System.nanoTime();
            assertThatThrownBy(() -> contender.acquire(contenderConnection, key))
                    .isInstanceOf(SQLException.class);
            long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;
            assertThat(elapsedMs)
                    .as("lock wait should honour the 1s lock_timeout")
                    .isBetween(500L, 10_000L);

            contender.resetTimeout(contenderConnection);
            assertThat(showLockTimeout(contenderConnection)).isIn("0", "0ms");
            assertThat(advisoryLocksHeld(contenderConnection)).isZero();

            holder.unlock(holderConnection, key);
            assertThat(tryAdvisoryLock(contenderConnection, key)).isTrue();
            unlockRaw(contenderConnection, key);
            assertThat(advisoryLocksHeld(contenderConnection)).isZero();
        }
    }

    @Test
    void unlockFailsWhenTheSessionDoesNotHoldTheLock() throws Exception {
        long key = nonZeroKey();
        AdvisorySyncLock lock = new AdvisorySyncLock(2);
        try (Connection connection = dataSource.getConnection()) {
            assertThatThrownBy(() -> lock.unlock(connection, key)).isInstanceOf(SQLException.class);
        }
    }

    private static long nonZeroKey() {
        long key = ThreadLocalRandom.current().nextLong();
        return key == 0L ? 1L : key;
    }

    private static String showLockTimeout(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("show lock_timeout")) {
            resultSet.next();
            return resultSet.getString(1);
        }
    }

    private static long advisoryLocksHeld(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "select count(*) from pg_locks where pid = pg_backend_pid() "
                                + "and locktype = 'advisory'")) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    private static boolean tryAdvisoryLock(Connection connection, long key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select pg_try_advisory_lock(?)")) {
            statement.setLong(1, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getBoolean(1);
            }
        }
    }

    private static void unlockRaw(Connection connection, long key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select pg_advisory_unlock(?)")) {
            statement.setLong(1, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
            }
        }
    }
}
