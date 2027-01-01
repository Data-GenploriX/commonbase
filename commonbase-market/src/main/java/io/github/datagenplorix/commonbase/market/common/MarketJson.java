package io.github.datagenplorix.commonbase.market.common;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON text codec for the market snapshot columns ({@code mkt_product.field_ids},
 * {@code mkt_product.tags}, {@code mkt_product_version.field_ids}). Those
 * columns store a JSON array text; product versions keep the exact encoded
 * snapshot produced at submit time, so snapshots are immutable.
 */
public final class MarketJson {

    private static final JsonMapper MAPPER = JsonMapper.builderWithJackson2Defaults().build();
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private MarketJson() {
    }

    /**
     * Generic JSON encoding for small snapshot values (for example the version
     * field binding list). Only project-internal snapshot records are encoded.
     */
    public static String encode(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("failed to encode market JSON snapshot", exception);
        }
    }

    /**
     * Generic JSON decoding; returns {@code null} for a null/blank stored value
     * and throws {@link IllegalStateException} for malformed JSON so callers can
     * apply fail-closed snapshot handling.
     */
    public static <T> T decode(String raw, TypeReference<T> type) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readValue(raw, type);
        } catch (JacksonException exception) {
            throw new IllegalStateException("invalid stored JSON snapshot", exception);
        }
    }

    public static String encodeUuidList(List<UUID> ids) {
        List<String> values = new ArrayList<>(ids == null ? 0 : ids.size());
        if (ids != null) {
            for (UUID id : ids) {
                values.add(id.toString());
            }
        }
        return encodeStringList(values);
    }

    public static String encodeStringList(List<String> values) {
        try {
            return MAPPER.writeValueAsString(values == null ? List.of() : values);
        } catch (JacksonException exception) {
            throw new IllegalStateException("failed to encode market JSON snapshot", exception);
        }
    }

    public static List<UUID> decodeUuidList(String raw) {
        List<String> values = decodeStringList(raw);
        List<UUID> result = new ArrayList<>(values.size());
        for (String value : values) {
            try {
                result.add(UUID.fromString(value));
            } catch (IllegalArgumentException exception) {
                throw new IllegalStateException("invalid UUID in stored JSON snapshot: " + value, exception);
            }
        }
        return List.copyOf(result);
    }

    public static List<String> decodeStringList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            List<String> values = MAPPER.readValue(raw, STRING_LIST);
            return values == null ? List.of() : List.copyOf(values);
        } catch (JacksonException exception) {
            throw new IllegalStateException("invalid stored JSON snapshot", exception);
        }
    }
}
