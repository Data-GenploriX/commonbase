package io.github.datagenplorix.commonbase.governance.connector;

/**
 * Raised when a metadata connector cannot connect to or read from a source.
 * Messages are sanitized by the connector and never contain credentials.
 */
public class MetadataConnectorException extends RuntimeException {

    public MetadataConnectorException(String message) {
        super(message);
    }

    public MetadataConnectorException(String message, Throwable cause) {
        super(message, cause);
    }
}
