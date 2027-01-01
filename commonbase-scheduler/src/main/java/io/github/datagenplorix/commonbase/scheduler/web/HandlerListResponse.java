package io.github.datagenplorix.commonbase.scheduler.web;

import java.util.List;

/**
 * Response body for {@code GET /api/v1/scheduler/handlers}.
 */
public record HandlerListResponse(List<HandlerView> items) {
}
