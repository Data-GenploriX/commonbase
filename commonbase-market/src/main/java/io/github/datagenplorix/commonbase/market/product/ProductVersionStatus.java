package io.github.datagenplorix.commonbase.market.product;

/**
 * Immutable product version status stored in {@code mkt_product_version.status}.
 * A version is created as {@code PENDING_REVIEW}; approval makes it
 * {@code PUBLISHED} (and supersedes the previous published version), rejection
 * makes it {@code REJECTED}. Submitted snapshots are never edited or deleted.
 */
public enum ProductVersionStatus {

    PENDING_REVIEW,
    PUBLISHED,
    REJECTED,
    SUPERSEDED
}
