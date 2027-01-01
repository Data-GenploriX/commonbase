package io.github.datagenplorix.commonbase.engine.jdbc;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Small URL helper for engine adapters: appends timeout/streaming parameters
 * only when they are not already present in the JDBC URL, preserving explicit
 * user settings and their spelling.
 */
final class JdbcUrlSupport {

    private JdbcUrlSupport() {
    }

    /**
     * @param jdbcUrl  original URL
     * @param defaults alternating parameter name/value pairs
     */
    static String appendDefaults(String jdbcUrl, String... defaults) {
        String trimmed = jdbcUrl.trim();
        int queryStart = trimmed.indexOf('?');
        String base = queryStart >= 0 ? trimmed.substring(0, queryStart) : trimmed;
        String query = queryStart >= 0 ? trimmed.substring(queryStart + 1) : "";
        Map<String, String> parameters = new LinkedHashMap<>();
        if (!query.isEmpty()) {
            for (String pair : query.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int equals = pair.indexOf('=');
                String key = (equals >= 0 ? pair.substring(0, equals) : pair)
                        .trim()
                        .toLowerCase(Locale.ROOT);
                parameters.putIfAbsent(key, pair);
            }
        }
        boolean changed = false;
        for (int index = 0; index + 1 < defaults.length; index += 2) {
            String key = defaults[index];
            String value = defaults[index + 1];
            String normalizedKey = key.toLowerCase(Locale.ROOT);
            if (!parameters.containsKey(normalizedKey)) {
                parameters.put(normalizedKey, key + "=" + value);
                changed = true;
            }
        }
        if (!changed) {
            return trimmed;
        }
        return base + "?" + String.join("&", parameters.values());
    }
}
