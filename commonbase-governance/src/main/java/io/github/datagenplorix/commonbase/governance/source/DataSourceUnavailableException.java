package io.github.datagenplorix.commonbase.governance.source;

/**
 * Raised by the internal {@link DataSourceConnectionResolver} when a data source
 * exists but cannot be used for querying (for example because it is disabled or
 * its stored password cannot be decrypted). The message is safe to show to
 * operators and never contains credentials.
 */
public class DataSourceUnavailableException extends RuntimeException {

    public DataSourceUnavailableException(String message) {
        super(message);
    }

    public DataSourceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
