package io.github.datagenplorix.commonbase.governance.connector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Dispatches metadata operations by data source type. Only connectors that
 * advertise a valid URL prefix are accepted, and JDBC URLs are validated
 * centrally so passwords can never be stored inside a URL.
 */
@Component
public class MetadataConnectorRegistry {

    private final Map<String, MetadataConnector> connectors;

    public MetadataConnectorRegistry(List<MetadataConnector> connectors) {
        Map<String, MetadataConnector> sorted = new TreeMap<>();
        for (MetadataConnector connector : connectors) {
            String type = normalize(connector.sourceType());
            if (type.isEmpty()) {
                throw new IllegalStateException(
                        "MetadataConnector " + connector.getClass().getName() + " must declare sourceType()");
            }
            MetadataConnector previous = sorted.putIfAbsent(type, connector);
            if (previous != null) {
                throw new IllegalStateException("Duplicate MetadataConnector sourceType '" + type + "': "
                        + previous.getClass().getName() + " and " + connector.getClass().getName());
            }
        }
        this.connectors = Collections.unmodifiableMap(sorted);
    }

    public List<SourceTypeInfo> sourceTypes() {
        List<SourceTypeInfo> items = new ArrayList<>();
        for (MetadataConnector connector : connectors.values()) {
            items.add(new SourceTypeInfo(
                    connector.sourceType(),
                    connector.label(),
                    connector.capabilities().capabilities()));
        }
        return items;
    }

    public boolean supports(String sourceType) {
        return connectors.containsKey(normalize(sourceType));
    }

    /**
     * @throws BadRequestException for null, blank or unsupported source types
     */
    public MetadataConnector require(String sourceType) {
        String normalized = normalize(sourceType);
        if (normalized.isEmpty()) {
            throw new BadRequestException("sourceType must not be blank");
        }
        MetadataConnector connector = connectors.get(normalized);
        if (connector == null) {
            throw new BadRequestException("unsupported sourceType: " + sourceType);
        }
        return connector;
    }

    /**
     * Validates the source type and JDBC URL before a data source is saved.
     */
    public void validateJdbcUrl(String sourceType, String jdbcUrl) {
        MetadataConnector connector = require(sourceType);
        try {
            JdbcUrlPolicy.validate(jdbcUrl, connector.jdbcUrlPrefix());
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(exception.getMessage());
        }
    }

    public static String normalize(String sourceType) {
        return sourceType == null ? "" : sourceType.trim().toUpperCase(Locale.ROOT);
    }
}
