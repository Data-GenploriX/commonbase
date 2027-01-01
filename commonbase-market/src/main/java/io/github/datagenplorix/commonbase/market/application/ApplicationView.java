package io.github.datagenplorix.commonbase.market.application;

import java.time.Instant;
import java.util.UUID;

/**
 * Application view. {@code productStatus} is the current status of the
 * product (supplemental, useful in the review queue); {@code grantId} is set
 * once the application has been approved and a grant exists.
 */
public record ApplicationView(
        UUID id,
        UUID productId,
        String productCode,
        String productName,
        String productStatus,
        String applicant,
        String purpose,
        Instant requestedExpiresAt,
        String status,
        String reviewer,
        String reviewComment,
        Instant reviewedAt,
        Instant createdAt,
        Instant updatedAt,
        UUID grantId) {
}
