package io.github.datagenplorix.commonbase.analytics.query;

import java.util.UUID;

/**
 * One sort instruction: dataset field and direction ({@code ASC}/{@code DESC}).
 */
public record SortRequest(UUID fieldId, String direction) {
}
