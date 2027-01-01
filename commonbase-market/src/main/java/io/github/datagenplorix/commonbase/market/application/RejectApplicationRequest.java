package io.github.datagenplorix.commonbase.market.application;

/**
 * {@code POST /api/v1/market/applications/{id}/reject} request body. The whole
 * body is optional.
 *
 * @param comment optional review comment, at most 1024 characters
 */
public record RejectApplicationRequest(String comment) {
}
