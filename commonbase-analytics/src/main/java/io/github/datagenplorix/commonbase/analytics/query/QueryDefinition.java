package io.github.datagenplorix.commonbase.analytics.query;

import java.util.List;
import java.util.UUID;

/**
 * Stored query plan of a template or a dataset query body without pagination:
 * selected dataset fields, filters and sort instructions.
 */
public record QueryDefinition(List<UUID> fields, List<FilterRequest> filters, List<SortRequest> sort) {
}
