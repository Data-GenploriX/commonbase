package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PolicyVersionTest {

    private static final Instant OLDER = Instant.parse("2026-12-30T02:00:00Z");
    private static final Instant NEWER = Instant.parse("2026-12-30T03:00:00Z");

    @Test
    void emptyTableHasStableVersion() {
        assertThat(PolicyVersion.of(List.of())).isEqualTo(PolicyVersion.of(null));
    }

    @Test
    void equalContentProducesSameVersionRegardlessOfRowOrder() {
        DataPermissionPolicy first = policy(1L, "2", "col:orders.customer_phone", OLDER);
        DataPermissionPolicy second = policy(2L, "3", "col:orders.customer_email", NEWER);

        assertThat(PolicyVersion.of(List.of(first, second)))
                .isEqualTo(PolicyVersion.of(List.of(second, first)));
    }

    @Test
    void versionChangesWhenNonLatestPolicyIsUpdated() {
        DataPermissionPolicy older = policy(1L, "2", "col:orders.customer_phone", OLDER);
        DataPermissionPolicy newer = policy(2L, "3", "col:orders.customer_email", NEWER);
        long before = PolicyVersion.of(List.of(older, newer));

        older.setResourceId("col:orders.customer_address");
        older.setUpdatedAt(OLDER.plusSeconds(30));
        long after = PolicyVersion.of(List.of(older, newer));

        assertThat(older.getUpdatedAt()).isBefore(newer.getUpdatedAt());
        assertThat(after).isNotEqualTo(before);
    }

    @Test
    void versionChangesWhenOnlyUpdateTimestampChanges() {
        DataPermissionPolicy policy = policy(1L, "2", "col:orders.customer_phone", OLDER);
        long before = PolicyVersion.of(List.of(policy));

        policy.setUpdatedAt(OLDER.plusSeconds(1));

        assertThat(PolicyVersion.of(List.of(policy))).isNotEqualTo(before);
    }

    @Test
    void versionChangesWhenPolicyIsAddedOrRemoved() {
        DataPermissionPolicy first = policy(1L, "2", "col:orders.customer_phone", OLDER);
        DataPermissionPolicy second = policy(2L, "3", "col:orders.customer_email", NEWER);
        long single = PolicyVersion.of(List.of(first));
        long both = PolicyVersion.of(List.of(first, second));

        assertThat(both).isNotEqualTo(single);
        assertThat(PolicyVersion.of(List.of(first))).isEqualTo(single);
    }

    @Test
    void versionChangesWhenEnabledFlagChanges() {
        DataPermissionPolicy policy = policy(1L, "2", "col:orders.customer_phone", OLDER);
        long before = PolicyVersion.of(List.of(policy));

        policy.setEnabled(false);

        assertThat(PolicyVersion.of(List.of(policy))).isNotEqualTo(before);
    }

    @Test
    void databaseContentDigestUsesFirst64Bits() {
        String digest = "0123456789abcdef" + "f".repeat(48);

        assertThat(PolicyVersion.fromContentDigest(digest))
                .isEqualTo(Long.parseUnsignedLong("0123456789abcdef", 16));
    }

    @Test
    void databaseContentDigestRejectsMissingOrShortDigest() {
        assertThatThrownBy(() -> PolicyVersion.fromContentDigest(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PolicyVersion.fromContentDigest("abc"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static DataPermissionPolicy policy(long id, String subjectId, String resourceId, Instant updatedAt) {
        DataPermissionPolicy policy = new DataPermissionPolicy();
        ReflectionTestUtils.setField(policy, "id", id);
        policy.setSubjectType("ROLE");
        policy.setSubjectId(subjectId);
        policy.setResourceType("COLUMN");
        policy.setResourceId(resourceId);
        policy.setAction("QUERY");
        policy.setEffect(PolicyEffect.MASK);
        policy.setMaskType(MaskType.PARTIAL);
        policy.setEnabled(true);
        policy.setCreatedBy("tester");
        policy.setCreatedAt(OLDER);
        policy.setUpdatedBy("tester");
        policy.setUpdatedAt(updatedAt);
        return policy;
    }
}
