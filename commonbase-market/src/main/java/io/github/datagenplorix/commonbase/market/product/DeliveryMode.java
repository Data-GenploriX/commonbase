package io.github.datagenplorix.commonbase.market.product;

import java.util.Locale;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;

/**
 * Delivery mode of a product snapshot: {@code API} may only be queried,
 * {@code FILE} may only be exported as CSV.
 */
public enum DeliveryMode {

    API,
    FILE;

    public static DeliveryMode parseRequired(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("deliveryMode is required (allowed: API, FILE)");
        }
        try {
            return DeliveryMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("unsupported deliveryMode: " + raw + " (allowed: API, FILE)");
        }
    }
}
