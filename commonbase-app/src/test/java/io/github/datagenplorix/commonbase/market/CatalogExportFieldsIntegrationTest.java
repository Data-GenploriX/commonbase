package io.github.datagenplorix.commonbase.market;

import static io.github.datagenplorix.commonbase.market.MarketTestSupport.asMap;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.assertError;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.get;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.items;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.listOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.postForBytes;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.total;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.MarketActor;
import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.PublishedProduct;

/**
 * Phase 8 M2: catalog metadata exposes two action-specific field lists for the
 * current user — {@code allowedFields} (QUERY) and {@code exportAllowedFields}
 * (EXPORT). A FILE product's UI uses {@code exportAllowedFields}, so fields
 * that are QUERY DENY / EXPORT ALLOW remain exportable, fields that are EXPORT
 * DENY are hidden, and mask types are reported per action. The engine remains
 * the authority at export time.
 */
class CatalogExportFieldsIntegrationTest extends MarketIntegrationTestBase {

    @Test
    void catalogExportAllowedFieldsFollowExportPolicyForFileProduct() {
        List<UUID> allFields = List.of(
                fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("phone"),
                fieldIds.get("email"), fieldIds.get("balance"), fieldIds.get("status"),
                fieldIds.get("note"));
        PublishedProduct product = publishProduct("market-exportfields", allFields, "FILE");
        MarketActor consumer = consumer();
        MarketActor approver = approver();

        // email: QUERY DENY, EXPORT allow. balance: QUERY allow, EXPORT DENY.
        // phone: QUERY MASK PARTIAL, EXPORT MASK NULL. note: no policy at all.
        createColumnPolicy(consumer.userId(), customerColumns.get("email"), "QUERY", "DENY", null);
        createColumnPolicy(consumer.userId(), customerColumns.get("balance"), "EXPORT", "DENY", null);
        createColumnPolicy(consumer.userId(), customerColumns.get("phone"), "QUERY", "MASK", "PARTIAL");
        createColumnPolicy(consumer.userId(), customerColumns.get("phone"), "EXPORT", "MASK", "NULL");

        // --- catalog detail: two differently filtered/marked field lists --------
        ResponseEntity<Map<String, Object>> detail = get(
                restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token());
        assertThat(detail.getStatusCode()).as("catalog detail: %s", detail.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> detailBody = detail.getBody();
        assertThat(allowedFieldNames(detailBody))
                .containsExactly("id", "customer_name", "phone", "balance", "status", "note");
        assertThat(exportFieldNames(detailBody))
                .containsExactly("id", "customer_name", "phone", "email", "status", "note");
        // QUERY DENY / EXPORT ALLOW field is absent from allowedFields but present here.
        assertThat(allowedFieldNames(detailBody)).doesNotContain("email");
        Map<String, Object> exportEmail = fieldByName(detailBody, "exportAllowedFields", "email");
        assertThat(exportEmail)
                .containsEntry("fieldId", fieldIds.get("email").toString())
                .containsEntry("dataType", "VARCHAR(128)")
                .containsEntry("masked", false);
        assertThat(exportEmail.get("maskType")).isNull();
        // QUERY ALLOW / EXPORT DENY field is present in allowedFields but hidden here.
        assertThat(allowedFieldNames(detailBody)).contains("balance");
        assertThat(exportFieldNames(detailBody)).doesNotContain("balance");
        // MASK flags and mask types are evaluated per action.
        assertThat(fieldByName(detailBody, "allowedFields", "phone"))
                .containsEntry("masked", true).containsEntry("maskType", "PARTIAL");
        assertThat(fieldByName(detailBody, "exportAllowedFields", "phone"))
                .containsEntry("masked", true).containsEntry("maskType", "NULL");
        // Unmasked fields carry masked=false / maskType=null in both lists.
        assertThat(fieldByName(detailBody, "allowedFields", "id"))
                .containsEntry("masked", false);
        assertThat(fieldByName(detailBody, "allowedFields", "id").get("maskType")).isNull();
        assertThat(fieldByName(detailBody, "exportAllowedFields", "id"))
                .containsEntry("masked", false);
        assertThat(fieldByName(detailBody, "exportAllowedFields", "id").get("maskType")).isNull();
        // Catalog fieldIds keeps its documented meaning: the QUERY-visible field IDs.
        assertThat(listOf(detailBody, "fieldIds").stream().map(String::valueOf).toList())
                .containsExactly(
                        fieldIds.get("id").toString(), fieldIds.get("customer_name").toString(),
                        fieldIds.get("phone").toString(), fieldIds.get("balance").toString(),
                        fieldIds.get("status").toString(), fieldIds.get("note").toString());
        // Metadata comes from the frozen version binding snapshot.
        assertThat(fieldByName(detailBody, "exportAllowedFields", "email"))
                .containsEntry("fieldId", fieldIds.get("email").toString())
                .containsEntry("dataType", "VARCHAR(128)");

        // --- catalog list items expose the same exportAllowedFields ------------
        ResponseEntity<Map<String, Object>> list = get(
                restTemplate, "/api/v1/market/catalog?keyword=" + product.code(), consumer.token());
        assertThat(total(list)).isEqualTo(1L);
        Map<String, Object> item = items(list).get(0);
        assertThat(item).containsEntry("deliveryMode", "FILE");
        assertThat(allowedFieldNames(item))
                .containsExactly("id", "customer_name", "phone", "balance", "status", "note");
        assertThat(exportFieldNames(item))
                .containsExactly("id", "customer_name", "phone", "email", "status", "note");
        assertThat(fieldByName(item, "exportAllowedFields", "phone"))
                .containsEntry("masked", true).containsEntry("maskType", "NULL");
        assertThat(fieldByName(item, "allowedFields", "phone"))
                .containsEntry("masked", true).containsEntry("maskType", "PARTIAL");
        assertThat(fieldByName(item, "exportAllowedFields", "email"))
                .containsEntry("dataType", "VARCHAR(128)");

        grantFor(product.id(), consumer, approver);

        // --- export using the EXPORT-visible subset succeeds --------------------
        // email is exported (QUERY DENY does not apply to EXPORT); phone is
        // NULL-masked (empty CSV field); note is neutralized by the engine.
        ResponseEntity<byte[]> exported = postForBytes(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/export",
                mapOf(
                        "fields", List.of(
                                fieldIds.get("id"), fieldIds.get("customer_name"),
                                fieldIds.get("phone"), fieldIds.get("email"), fieldIds.get("note")),
                        "sort", List.of(mapOf("fieldId", fieldIds.get("id"), "direction", "ASC"))),
                consumer.token());
        assertThat(exported.getStatusCode()).as("export status").isEqualTo(HttpStatus.OK);
        assertThat(exported.getHeaders().getContentType().toString())
                .contains("text/csv").contains("charset=UTF-8");
        assertThat(exported.getHeaders().getFirst("Content-Disposition"))
                .contains("product-" + product.code() + "-v1.csv");
        assertThat(exported.getHeaders().getFirst("X-Export-Max-Rows")).isEqualTo("1000");
        String csv = new String(exported.getBody(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("id,customer_name,phone,email,note\r\n");
        assertThat(csv).contains("1,Alice,,alice@example.com,plain\r\n");
        assertThat(csv).contains("2,Bob,,bob@example.com,\r\n");
        assertThat(csv).contains("5,Eve,,eve@example.com,'=SUM(A1)\r\n");
        // Phone is NULL-masked (empty) and no raw phone value leaks; email is
        // present because EXPORT allows it even though QUERY denies it.
        assertThat(csv)
                .doesNotContain("13800138000").doesNotContain("13900139000")
                .doesNotContain("13700137000").doesNotContain("13600136000")
                .doesNotContain("1*********0")
                .contains("alice@example.com").contains("bob@example.com");

        // --- EXPORT DENY: hidden from exportAllowedFields and rejected by the engine
        ResponseEntity<byte[]> deniedBalance = postForBytes(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/export",
                mapOf("fields", List.of(fieldIds.get("id"), fieldIds.get("balance"))),
                consumer.token());
        assertThat(deniedBalance.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(deniedBalance.getHeaders().getContentType().toString()).contains("application/json");
        String deniedBalanceBody = new String(deniedBalance.getBody(), StandardCharsets.UTF_8);
        assertThat(deniedBalanceBody)
                .contains("\"error\":\"forbidden\"").contains("column access denied")
                .contains(customerColumns.get("balance").toString())
                .doesNotContain("12345.67").doesNotContain("id,customer_name");
        // Default export = all version-allowed fields; only balance is EXPORT DENY,
        // so the error names balance and not the EXPORT-allowed email column.
        ResponseEntity<byte[]> deniedDefault = postForBytes(
                restTemplate,
                "/api/v1/market/products/" + product.id() + "/export",
                mapOf(),
                consumer.token());
        assertThat(deniedDefault.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        String deniedDefaultBody = new String(deniedDefault.getBody(), StandardCharsets.UTF_8);
        assertThat(deniedDefaultBody)
                .contains("\"error\":\"forbidden\"").contains("column access denied")
                .contains(customerColumns.get("balance").toString())
                .doesNotContain(customerColumns.get("email").toString())
                .doesNotContain("alice@example.com");

        // Catalog stays available and the grant stays active after denied exports.
        assertThat(get(restTemplate, "/api/v1/market/catalog/" + product.id(), consumer.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // --- audit closure -------------------------------------------------------
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "MKT_DELIVERY_EXPORT", "success"))
                .hasSize(1);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "MKT_DELIVERY_EXPORT", "failed"))
                .hasSize(2);
        List<Map<String, Object>> exportSuccess = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "EXPORT", "success");
        assertThat(exportSuccess).hasSize(1);
        assertThat((String) exportSuccess.get(0).get("detail"))
                .contains("columns=5").contains("maskedColumns=1").contains("rows=5");
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "EXPORT", "failed")).hasSize(2);
        List<Map<String, Object>> denyAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "POLICY_DENY", "denied");
        assertThat(denyAudits).hasSize(2);
        assertThat(denyAudits).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "data_source")
                    .containsEntry("resource_id", String.valueOf(sourceId));
            String auditDetail = (String) row.get("detail");
            assertThat(auditDetail).contains("action=EXPORT")
                    .contains("columnIds=" + customerColumns.get("balance"));
        });
        List<Map<String, Object>> maskAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "POLICY_MASK", "success");
        assertThat(maskAudits).hasSize(1);
        assertThat((String) maskAudits.get(0).get("detail"))
                .contains("action=EXPORT").contains("maskedColumns=1").contains("maskTypes=NULL");
        // No QUERY/POLICY decisions ran during catalog metadata evaluation.
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "success")).isEmpty();
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, consumer.username(), "QUERY", "failed")).isEmpty();
        for (Map<String, Object> row : MarketTestSupport.auditRows(jdbcTemplate, consumer.username())) {
            String auditDetail = String.valueOf(row.get("detail"));
            assertThat(auditDetail)
                    .doesNotContain("13800138000")
                    .doesNotContain("13900139000")
                    .doesNotContain("alice@example.com")
                    .doesNotContain("bob@example.com")
                    .doesNotContain("12345.67")
                    .doesNotContain("SUM(A1)");
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static List<Map<String, Object>> fieldsOf(Map<String, Object> body, String key) {
        return listOf(body, key).stream().map(MarketTestSupport::asMap).toList();
    }

    private static List<String> allowedFieldNames(Map<String, Object> body) {
        return fieldNames(body, "allowedFields");
    }

    private static List<String> exportFieldNames(Map<String, Object> body) {
        return fieldNames(body, "exportAllowedFields");
    }

    private static List<String> fieldNames(Map<String, Object> body, String key) {
        return fieldsOf(body, key).stream().map(field -> (String) field.get("fieldName")).toList();
    }

    private static Map<String, Object> fieldByName(Map<String, Object> body, String key, String fieldName) {
        return fieldsOf(body, key).stream()
                .filter(field -> fieldName.equals(field.get("fieldName")))
                .findFirst()
                .orElseThrow();
    }
}
