package io.github.datagenplorix.commonbase.governance.metadata;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.sql.Connection;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

/**
 * Unit coverage for discarding a connection whose advisory lock could not be
 * released so it is never returned to the pool with a leaked session lock.
 */
class AdvisorySyncLockUnitTest {

    @Test
    void discardAbortsConnectionSoItIsNotReused() throws Exception {
        Connection connection = mock(Connection.class);
        AdvisorySyncLock.discard(connection);
        verify(connection).abort(any());
        verify(connection, never()).close();
    }

    @Test
    void discardFallsBackToCloseWhenAbortFails() throws Exception {
        Connection connection = mock(Connection.class);
        doThrow(new SQLException("abort not supported")).when(connection).abort(any());
        AdvisorySyncLock.discard(connection);
        verify(connection).close();
    }
}
