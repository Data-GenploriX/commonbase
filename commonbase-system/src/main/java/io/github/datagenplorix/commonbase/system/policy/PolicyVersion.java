package io.github.datagenplorix.commonbase.system.policy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Content-addressed version of the whole policy table.
 *
 * <p>The version is the first 64 bits of a SHA-256 digest over every policy row
 * (all persisted fields, ordered by id). Any create, delete or update - including
 * an update of a policy whose {@code updated_at} is older than other rows -
 * changes the digested content and therefore the version. This avoids the blind
 * spots of {@code count}/{@code max(id)}/{@code max(updated_at)} aggregates,
 * where updating a non-latest row left the version unchanged.</p>
 *
 * <p>{@link PermissionEvaluator} uses {@link #fromContentDigest(String)} with
 * the digest computed inside the database, so column evaluation never loads the
 * whole policy table into the JVM. {@link #of(Collection)} is the pure-Java
 * content hash over an in-memory snapshot (used for tests and for callers that
 * already hold the rows).</p>
 */
public final class PolicyVersion {

    private static final byte NULL_MARKER = 0;
    private static final byte VALUE_MARKER = 1;
    private static final byte ROW_SEPARATOR = (byte) 0xFF;

    private PolicyVersion() {
    }

    public static long of(Collection<DataPermissionPolicy> policies) {
        List<DataPermissionPolicy> ordered = policies == null
                ? List.of()
                : policies.stream()
                        .filter(Objects::nonNull)
                        .sorted(Comparator.comparing(
                                DataPermissionPolicy::getId,
                                Comparator.nullsLast(Comparator.<Long>naturalOrder())))
                        .toList();
        MessageDigest digest = newDigest();
        updateInt(digest, ordered.size());
        for (DataPermissionPolicy policy : ordered) {
            updateText(digest, policy.getId() == null ? null : String.valueOf(policy.getId()));
            updateText(digest, policy.getSubjectType());
            updateText(digest, policy.getSubjectId());
            updateText(digest, policy.getResourceType());
            updateText(digest, policy.getResourceId());
            updateText(digest, policy.getAction());
            updateText(digest, policy.getEffect() == null ? null : policy.getEffect().name());
            updateText(digest, policy.getMaskType() == null ? null : policy.getMaskType().name());
            updateText(digest, Boolean.toString(policy.isEnabled()));
            updateText(digest, policy.getCreatedBy());
            updateText(digest, policy.getCreatedAt() == null ? null : policy.getCreatedAt().toString());
            updateText(digest, policy.getUpdatedBy());
            updateText(digest, policy.getUpdatedAt() == null ? null : policy.getUpdatedAt().toString());
            digest.update(ROW_SEPARATOR);
        }
        return fromContentDigest(HexFormat.of().formatHex(digest.digest()));
    }

    /**
     * Converts a SHA-256 hex digest to the 64-bit policy version (first 8 bytes).
     */
    public static long fromContentDigest(String hexDigest) {
        if (hexDigest == null || hexDigest.length() < 16) {
            throw new IllegalArgumentException(
                    "policy content digest must contain at least 16 hex characters");
        }
        return Long.parseUnsignedLong(hexDigest.substring(0, 16), 16);
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static void updateInt(MessageDigest digest, int value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
    }

    private static void updateText(MessageDigest digest, String value) {
        if (value == null) {
            digest.update(NULL_MARKER);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(VALUE_MARKER);
        updateInt(digest, bytes.length);
        digest.update(bytes);
    }
}
