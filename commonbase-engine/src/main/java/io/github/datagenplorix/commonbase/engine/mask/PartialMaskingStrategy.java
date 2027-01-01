package io.github.datagenplorix.commonbase.engine.mask;

import java.math.BigDecimal;

import io.github.datagenplorix.commonbase.system.policy.MaskType;

/**
 * {@link MaskType#PARTIAL} strategy as frozen by the Phase 5 architecture:
 * strings and numbers keep the first and last character with the middle
 * replaced by {@code *}; empty values stay empty; values shorter than three
 * characters are replaced entirely by {@code *} (so two characters never leak
 * both ends).
 */
public final class PartialMaskingStrategy implements MaskingStrategy {

    @Override
    public MaskType maskType() {
        return MaskType.PARTIAL;
    }

    @Override
    public Object mask(Object value) {
        if (value == null) {
            return null;
        }
        String text = asText(value);
        if (text.isEmpty()) {
            return "";
        }
        int[] codePoints = text.codePoints().toArray();
        if (codePoints.length <= 2) {
            return "*".repeat(codePoints.length);
        }
        StringBuilder masked = new StringBuilder();
        masked.appendCodePoint(codePoints[0]);
        masked.append("*".repeat(codePoints.length - 2));
        masked.appendCodePoint(codePoints[codePoints.length - 1]);
        return masked.toString();
    }

    private static String asText(Object value) {
        if (value instanceof String string) {
            return string;
        }
        if (value instanceof CharSequence sequence) {
            return sequence.toString();
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (value instanceof byte[]) {
            // Binary content is never partially exposed.
            return "***";
        }
        if (value instanceof Number || value instanceof Boolean || value instanceof Character) {
            return String.valueOf(value);
        }
        return String.valueOf(value);
    }
}
