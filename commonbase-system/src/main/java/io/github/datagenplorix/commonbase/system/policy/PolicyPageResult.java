package io.github.datagenplorix.commonbase.system.policy;

import java.util.List;

/**
 * Paged response shape shared by the Phase 2 system APIs:
 * {@code { "items": [], "total": 0, "page": 1, "size": 20 }}.
 */
public record PolicyPageResult<T>(List<T> items, long total, int page, int size) {
}
