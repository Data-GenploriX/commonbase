package io.github.datagenplorix.commonbase.governance.connector;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Validation rules for JDBC URLs stored on governance data sources.
 *
 * <p>Only the allow-listed schemes are accepted. Credentials must never be
 * embedded in the URL (the password belongs in the encrypted password
 * column): standard {@code ?password=} / {@code user:pass@host} forms are
 * rejected, and so are the semicolon-delimited session properties used by
 * Hive and Impala JDBC URLs. Credential keys are matched case-insensitively
 * by substring for {@code password}/{@code passwd}/{@code pwd}, which covers
 * driver-specific names such as {@code trustStorePassword},
 * {@code keyStorePassword}, {@code SSLTrustStorePwd} and
 * {@code SSLKeyStorePwd}.
 *
 * <p>The policy also rejects driver options that would weaken the read-only
 * query guard or allow local file access: {@code preferQueryMode=simple}
 * (simple query mode permits multiple statements), {@code allowMultiQueries},
 * {@code allowLoadLocalInfile}, {@code allowUrlInLocalInfile},
 * {@code autoDeserialize}, load-local-infile path overrides and
 * class-loading interception hooks. Normal connection tuning parameters
 * ({@code connectTimeout}, {@code socketTimeout}, {@code useCursorFetch}, SSL
 * mode, trust store paths, etc.) are left untouched.
 */
final class JdbcUrlPolicy {

    /**
     * Boolean driver options that are only dangerous when enabled; an
     * explicit {@code false} is tolerated.
     */
    private static final Set<String> BOOLEAN_DANGEROUS_PARAMETERS = Set.of(
            "allowmultiqueries",
            "allowloadlocalinfile",
            "allowurlinlocalinfile",
            "autodeserialize");

    /**
     * Driver options that load code or enable file paths and are therefore
     * rejected whenever they are present, regardless of their value.
     */
    private static final Set<String> PRESENCE_DANGEROUS_PARAMETERS = Set.of(
            "allowloadlocalinfileinpath",
            "statementinterceptors",
            "queryinterceptors",
            "connectionlifecycleinterceptors",
            "exceptioninterceptors",
            "authenticationplugins",
            "defaultauthenticationplugin",
            "propertiestransform",
            "socketfactory",
            "sslfactory",
            "sslhostnameverifier");

    private static final Set<String> TRUE_VALUES = Set.of("true", "1", "yes", "on");

    private JdbcUrlPolicy() {
    }

    static void validate(String jdbcUrl, String expectedPrefix) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("jdbcUrl must not be blank");
        }
        String trimmed = jdbcUrl.trim();
        // The scheme prefix is matched exactly (lowercase only); mixed-case or
        // uppercase JDBC schemes are rejected instead of being silently accepted.
        if (!trimmed.startsWith(expectedPrefix)) {
            throw new IllegalArgumentException(
                    "jdbcUrl must start with the lowercase prefix " + expectedPrefix);
        }
        if (containsPassword(trimmed)) {
            throw new IllegalArgumentException("jdbcUrl must not contain a password");
        }
        for (UrlParameter parameter : parameters(trimmed)) {
            rejectDangerousParameter(parameter);
        }
    }

    private static void rejectDangerousParameter(UrlParameter parameter) {
        String key = parameter.key();
        String value = stripQuotes(parameter.value().trim()).toLowerCase(Locale.ROOT);
        if (key.equals("preferquerymode") && value.equals("simple")) {
            throw disallowed(parameter);
        }
        if (BOOLEAN_DANGEROUS_PARAMETERS.contains(key) && TRUE_VALUES.contains(value)) {
            throw disallowed(parameter);
        }
        if (PRESENCE_DANGEROUS_PARAMETERS.contains(key)) {
            throw disallowed(parameter);
        }
    }

    private static IllegalArgumentException disallowed(UrlParameter parameter) {
        return new IllegalArgumentException(
                "jdbcUrl contains a disallowed JDBC parameter: " + parameter.rawKey());
    }

    /**
     * A password in the authority part ({@code jdbc:...://user:pass@host}) is
     * rejected regardless of parameter scanning.
     */
    private static boolean authorityHasPassword(String jdbcUrl) {
        int schemeEnd = jdbcUrl.indexOf("://");
        if (schemeEnd < 0) {
            return false;
        }
        String rest = jdbcUrl.substring(schemeEnd + 3);
        int authorityEnd = rest.length();
        for (char delimiter : new char[] {'/', '?', ';', '#'}) {
            int index = rest.indexOf(delimiter);
            if (index >= 0 && index < authorityEnd) {
                authorityEnd = index;
            }
        }
        String authority = rest.substring(0, authorityEnd);
        int at = authority.lastIndexOf('@');
        return at >= 0 && authority.substring(0, at).contains(":");
    }

    private static boolean isCredentialKey(String normalizedKey) {
        return normalizedKey.contains("password")
                || normalizedKey.contains("passwd")
                || normalizedKey.contains("pwd");
    }

    /**
     * Extracts both {@code ?a=b&c=d} query parameters and Hive/Impala
     * {@code ;a=b;c=d} session properties. Keys and values are URL-decoded
     * before matching so percent-encoded spellings cannot bypass the checks.
     */
    private static List<UrlParameter> parameters(String jdbcUrl) {
        List<UrlParameter> parameters = new ArrayList<>();
        int queryStart = jdbcUrl.indexOf('?');
        if (queryStart >= 0) {
            String query = jdbcUrl.substring(queryStart + 1);
            int fragment = query.indexOf('#');
            if (fragment >= 0) {
                query = query.substring(0, fragment);
            }
            // Drivers normally separate query parameters with '&', but
            // Hive/Impala URLs also use ';'. Splitting on both means a mixed
            // URL such as ?allowMultiQueries=true;useSSL=false cannot hide a
            // dangerous parameter behind the other delimiter.
            for (String pair : query.split("[&;]")) {
                addParameter(parameters, pair);
            }
        }
        String[] segments = jdbcUrl.split(";");
        for (int index = 1; index < segments.length; index++) {
            String segment = segments[index];
            int questionMark = segment.indexOf('?');
            if (questionMark >= 0) {
                // The query portion was already handled above; keep only the
                // semicolon-delimited property part.
                segment = segment.substring(0, questionMark);
            }
            addParameter(parameters, segment);
        }
        return parameters;
    }

    private static void addParameter(List<UrlParameter> parameters, String pair) {
        if (pair == null || pair.isEmpty()) {
            return;
        }
        int equals = pair.indexOf('=');
        String rawKey = (equals >= 0 ? pair.substring(0, equals) : pair).trim();
        String rawValue = equals >= 0 ? pair.substring(equals + 1) : "";
        String key = decode(rawKey).trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) {
            return;
        }
        parameters.add(new UrlParameter(key, decode(rawValue), rawKey));
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            // Malformed percent sequences are compared verbatim; the drivers
            // reject such URLs themselves.
            return value;
        }
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1).trim();
            }
        }
        return value;
    }

    private record UrlParameter(String key, String value, String rawKey) {
    }

    /**
     * Appends timeout parameters that are not already present in the URL.
     * Existing parameters (and their original spelling/order) are preserved,
     * so callers can always override the defaults explicitly.
     *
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

    /**
     * @return whether the URL embeds a password in the authority part, a
     *         {@code ?}/{@code &}/{@code ;}-delimited parameter name, or a
     *         Hive/Impala session property
     */
    static boolean containsPassword(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return false;
        }
        String trimmed = jdbcUrl.trim();
        if (authorityHasPassword(trimmed)) {
            return true;
        }
        for (UrlParameter parameter : parameters(trimmed)) {
            if (isCredentialKey(parameter.key())) {
                return true;
            }
        }
        return false;
    }
}
