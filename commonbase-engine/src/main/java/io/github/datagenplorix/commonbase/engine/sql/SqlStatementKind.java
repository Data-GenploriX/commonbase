package io.github.datagenplorix.commonbase.engine.sql;

import java.util.Locale;
import java.util.Optional;

/**
 * Read-only SQL statement family accepted by the validator. Engines declare
 * which families they support through
 * {@code EngineCapabilities.allowedStatements()}.
 */
public enum SqlStatementKind {

    SELECT,
    WITH,
    SHOW,
    DESCRIBE,
    EXPLAIN;

    public static Optional<SqlStatementKind> fromKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(keyword.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }
}
