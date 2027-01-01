package io.github.datagenplorix.commonbase.engine.driver;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * Application-visible {@link Driver} wrapper around a driver loaded by an
 * isolated child class loader.
 *
 * <p>{@code DriverManager} only accepts a registered driver when the driver
 * class can be loaded by the caller's class loader. The real driver class is
 * hidden in the isolated loader, so this wrapper (which lives on the
 * application class path) is registered instead. Every call is delegated
 * with the child loader installed as the thread context class loader, so
 * driver internals that use the context loader for their own dependencies
 * resolve them from the external driver directory.</p>
 */
final class ExternalDriverShim implements Driver {

    private final Driver delegate;
    private final ClassLoader driverClassLoader;

    ExternalDriverShim(Driver delegate, ClassLoader driverClassLoader) {
        this.delegate = delegate;
        this.driverClassLoader = driverClassLoader;
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        ClassLoader previous = switchContext();
        try {
            return delegate.connect(url, info);
        } finally {
            restoreContext(previous);
        }
    }

    @Override
    public boolean acceptsURL(String url) throws SQLException {
        ClassLoader previous = switchContext();
        try {
            return delegate.acceptsURL(url);
        } finally {
            restoreContext(previous);
        }
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException {
        ClassLoader previous = switchContext();
        try {
            return delegate.getPropertyInfo(url, info);
        } finally {
            restoreContext(previous);
        }
    }

    @Override
    public int getMajorVersion() {
        ClassLoader previous = switchContext();
        try {
            return delegate.getMajorVersion();
        } finally {
            restoreContext(previous);
        }
    }

    @Override
    public int getMinorVersion() {
        ClassLoader previous = switchContext();
        try {
            return delegate.getMinorVersion();
        } finally {
            restoreContext(previous);
        }
    }

    @Override
    public boolean jdbcCompliant() {
        ClassLoader previous = switchContext();
        try {
            return delegate.jdbcCompliant();
        } finally {
            restoreContext(previous);
        }
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        ClassLoader previous = switchContext();
        try {
            return delegate.getParentLogger();
        } finally {
            restoreContext(previous);
        }
    }

    private ClassLoader switchContext() {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(driverClassLoader);
        return previous;
    }

    private static void restoreContext(ClassLoader previous) {
        Thread.currentThread().setContextClassLoader(previous);
    }
}
