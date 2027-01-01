package io.github.datagenplorix.commonbase.governance.connector;

import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.get;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.governance.source.GovernanceApiTestBase;
import io.github.datagenplorix.commonbase.governance.source.GovernanceIntegrationTest;

/**
 * Verifies that the new Hive/Spark/Impala metadata connectors are picked up by
 * Spring component scanning and appear in
 * {@code GET /api/v1/governance/source-types} without any hard-coded source
 * type list. The read-only endpoint requires the ADMIN account seeded by the
 * governance test support.
 */
@GovernanceIntegrationTest
class BigDataSourceTypesIntegrationTest extends GovernanceApiTestBase {

    @Test
    void sourceTypesEndpointAdvertisesBigDataConnectorsWithScopedCapabilities() {
        String token = adminToken(restTemplate);
        ResponseEntity<Map<String, Object>> response =
                get(restTemplate, "/api/v1/governance/source-types", token);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        Object bodyItems = response.getBody().get("items");
        assertThat(bodyItems).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> types = (List<Map<String, Object>>) bodyItems;

        assertThat(types).anySatisfy(type -> {
            assertThat(type).containsEntry("sourceType", "HIVE").containsEntry("label", "Hive");
            assertThat(capabilitiesOf(type))
                    .contains("SCHEMAS", "TABLES", "VIEWS", "COLUMNS", "COMMENTS")
                    .doesNotContain("PRIMARY_KEYS", "INDEXES");
        });
        assertThat(types).anySatisfy(type -> {
            assertThat(type).containsEntry("sourceType", "SPARK").containsEntry("label", "Spark");
            assertThat(capabilitiesOf(type))
                    .contains("SCHEMAS", "TABLES", "VIEWS", "COLUMNS", "COMMENTS")
                    .doesNotContain("PRIMARY_KEYS", "INDEXES");
        });
        assertThat(types).anySatisfy(type -> {
            assertThat(type).containsEntry("sourceType", "IMPALA").containsEntry("label", "Impala");
            assertThat(capabilitiesOf(type))
                    .contains("SCHEMAS", "TABLES", "VIEWS", "COLUMNS", "COMMENTS")
                    .doesNotContain("PRIMARY_KEYS", "INDEXES");
        });
        // Phase 4 source types remain advertised.
        assertThat(types).anySatisfy(type -> assertThat(type).containsEntry("sourceType", "POSTGRESQL"));
        assertThat(types).anySatisfy(type -> assertThat(type).containsEntry("sourceType", "MYSQL"));
    }

    private static List<String> capabilitiesOf(Map<String, Object> type) {
        Object capabilities = type.get("capabilities");
        assertThat(capabilities).isInstanceOf(List.class);
        return ((List<?>) capabilities).stream().map(String::valueOf).toList();
    }
}
