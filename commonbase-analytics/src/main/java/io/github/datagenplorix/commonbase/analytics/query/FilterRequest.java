package io.github.datagenplorix.commonbase.analytics.query;

import java.util.UUID;

/**
 * One filter of a dataset or cube query. {@code value} is the JSON scalar (or
 * array for {@code IN}); it is validated and bound as a JDBC parameter.
 */
public record FilterRequest(UUID fieldId, String operator, Object value) {
}
