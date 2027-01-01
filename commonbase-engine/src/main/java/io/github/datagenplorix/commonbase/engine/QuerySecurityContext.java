package io.github.datagenplorix.commonbase.engine;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Caller context for a query or export: the username used for column-level
 * policy evaluation, the action being performed and optional opaque request
 * context (for example a trace id) forwarded for diagnostics. The context must
 * not contain credentials.
 */
public record QuerySecurityContext(String username, QueryAction action, Map<String, Object> attributes) {

    public QuerySecurityContext {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        username = username.trim();
        action = action == null ? QueryAction.QUERY : action;
        attributes = attributes == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }

    public QuerySecurityContext(String username, QueryAction action) {
        this(username, action, Map.of());
    }
}
