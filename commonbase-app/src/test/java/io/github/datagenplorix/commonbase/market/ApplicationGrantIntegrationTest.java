package io.github.datagenplorix.commonbase.market;

import static io.github.datagenplorix.commonbase.market.MarketTestSupport.asMap;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.assertError;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.get;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.items;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.listOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.mapOf;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.post;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.total;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.unique;
import static io.github.datagenplorix.commonbase.market.MarketTestSupport.uuidOf;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.GrantFixture;
import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.MarketActor;
import io.github.datagenplorix.commonbase.market.MarketIntegrationTestBase.PublishedProduct;

/**
 * Phase 8 applications, approval and grants against real PostgreSQL: real
 * REST calls, RBAC, audit rows and the grant state derived from expiry and
 * revocation.
 */
class ApplicationGrantIntegrationTest extends MarketIntegrationTestBase {

    private static final List<UUID> NO_FIELDS = List.of();

    @Test
    void approvalCreatesGrantWithRequestedOverrideAndDefaultExpiry() {
        PublishedProduct product = publishProduct(
                "market-appr", List.of(fieldIds.get("id"), fieldIds.get("customer_name"), fieldIds.get("phone")));
        MarketActor consumer = consumer();
        MarketActor approver = approver();

        // --- application with a requested expiry ------------------------------
        OffsetDateTime requested = OffsetDateTime.now(ZoneOffset.UTC).plusDays(10)
                .truncatedTo(ChronoUnit.SECONDS);
        String purpose = "Quarterly customer analysis " + unique("purpose");
        Instant beforeApply = Instant.now();
        ResponseEntity<Map<String, Object>> applied = post(
                restTemplate,
                "/api/v1/market/applications",
                mapOf(
                        "productId", product.id(),
                        "purpose", purpose,
                        "requestedExpiresAt", requested.toString()),
                consumer.token());
        assertThat(applied.getStatusCode()).as("apply: %s", applied.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID applicationId = uuidOf(applied, "id");
        Instant afterApply = Instant.now();
        Map<String, Object> application = applied.getBody();
        assertThat(application)
                .containsEntry("productId", product.id().toString())
                .containsEntry("productCode", product.code())
                .containsEntry("productName", "Product " + product.code())
                .containsEntry("productStatus", "PUBLISHED")
                .containsEntry("applicant", consumer.username())
                .containsEntry("purpose", purpose)
                .containsEntry("status", "PENDING");
        assertThat(application.get("reviewer")).isNull();
        assertThat(application.get("reviewComment")).isNull();
        assertThat(application.get("reviewedAt")).isNull();
        assertThat(application.get("grantId")).isNull();
        assertThat(Instant.parse((String) application.get("requestedExpiresAt")))
                .isEqualTo(requested.toInstant());
        Instant createdAt = Instant.parse((String) application.get("createdAt"));
        assertThat(createdAt).isBetween(beforeApply.minusSeconds(1), afterApply.plusSeconds(1));

        // Duplicate PENDING for the same user/product is rejected.
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "duplicate", "requestedExpiresAt",
                        requested.toString()), consumer.token()),
                HttpStatus.CONFLICT, "conflict");
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_application where product_id = ? and applicant = ?",
                product.id(), consumer.username())).isEqualTo(1L);

        // The creator of the product is not the applicant: approval is allowed.
        Instant beforeApprove = Instant.now();
        ResponseEntity<Map<String, Object>> approved = post(
                restTemplate,
                "/api/v1/market/applications/" + applicationId + "/approve",
                mapOf("comment", "approved for analysis"),
                approver.token());
        Instant afterApprove = Instant.now();
        assertThat(approved.getStatusCode()).as("approve: %s", approved.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody())
                .containsEntry("status", "APPROVED")
                .containsEntry("reviewer", approver.username())
                .containsEntry("reviewComment", "approved for analysis");
        assertThat(approved.getBody().get("reviewedAt")).isNotNull();
        UUID grant1 = uuidOf(approved, "grantId");
        assertThat(grant1).isNotNull();

        // My grants: the approval created exactly one ACTIVE USER grant for the
        // applicant, using the requested expiry.
        ResponseEntity<Map<String, Object>> mine = get(
                restTemplate, "/api/v1/market/grants/mine", consumer.token());
        assertThat(mine.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(mine)).isEqualTo(1L);
        Map<String, Object> grant = items(mine).get(0);
        assertThat(grant)
                .containsEntry("id", grant1.toString())
                .containsEntry("productId", product.id().toString())
                .containsEntry("productCode", product.code())
                .containsEntry("productName", "Product " + product.code())
                .containsEntry("applicationId", applicationId.toString())
                .containsEntry("subjectType", "USER")
                .containsEntry("subjectId", consumer.username())
                .containsEntry("status", "ACTIVE")
                .containsEntry("grantedBy", approver.username());
        assertThat(grant.get("revokedBy")).isNull();
        assertThat(grant.get("revokedAt")).isNull();
        assertThat(grant.get("createdAt")).isNotNull();
        Instant startsAt = Instant.parse((String) grant.get("startsAt"));
        assertThat(startsAt).isBetween(beforeApprove.minusSeconds(1), afterApprove.plusSeconds(1));
        assertThat(Instant.parse((String) grant.get("expiresAt"))).isEqualTo(requested.toInstant());

        // Approving the same application again conflicts.
        assertError(post(restTemplate, "/api/v1/market/applications/" + applicationId + "/approve",
                mapOf("comment", "again"), approver.token()), HttpStatus.CONFLICT, "conflict");

        // --- override at approval wins over the requested expiry --------------
        OffsetDateTime requested2 = OffsetDateTime.now(ZoneOffset.UTC).plusDays(5)
                .truncatedTo(ChronoUnit.SECONDS);
        OffsetDateTime override = OffsetDateTime.now(ZoneOffset.UTC).plusDays(20)
                .truncatedTo(ChronoUnit.SECONDS);
        UUID application2 = apply(consumer, product.id(), "second usage", requested2.toString());
        ResponseEntity<Map<String, Object>> approved2 = post(
                restTemplate,
                "/api/v1/market/applications/" + application2 + "/approve",
                mapOf("expiresAt", override.toString()),
                approver.token());
        assertThat(approved2.getStatusCode()).as("approve override: %s", approved2.getBody())
                .isEqualTo(HttpStatus.OK);
        UUID grant2 = uuidOf(approved2, "grantId");
        Map<String, Object> grant2View = grantById(consumer.token(), grant2);
        assertThat(Instant.parse((String) grant2View.get("expiresAt"))).isEqualTo(override.toInstant());
        assertThat(grant2View).containsEntry("status", "ACTIVE");

        // --- no requested expiry, no override -> 30 days from approval --------
        UUID application3 = apply(consumer, product.id(), "default expiry usage", null);
        Instant beforeDefault = Instant.now();
        ResponseEntity<Map<String, Object>> approved3 = post(
                restTemplate,
                "/api/v1/market/applications/" + application3 + "/approve",
                mapOf(),
                approver.token());
        Instant afterDefault = Instant.now();
        assertThat(approved3.getStatusCode()).as("approve default: %s", approved3.getBody())
                .isEqualTo(HttpStatus.OK);
        UUID grant3 = uuidOf(approved3, "grantId");
        Instant expires3 = Instant.parse((String) grantById(consumer.token(), grant3).get("expiresAt"));
        assertThat(expires3)
                .isAfterOrEqualTo(beforeDefault.plus(30, ChronoUnit.DAYS).minusSeconds(1))
                .isBeforeOrEqualTo(afterDefault.plus(30, ChronoUnit.DAYS).plusSeconds(1));

        // --- elapsed requested expiry blocks approval until overridden ---------
        UUID application4 = apply(consumer, product.id(), "elapsed requested expiry", null);
        jdbcTemplate.update(
                "update mkt_product_application set requested_expires_at = ? where id = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(3600)),
                application4);
        ResponseEntity<Map<String, Object>> blocked = post(
                restTemplate,
                "/api/v1/market/applications/" + application4 + "/approve",
                mapOf("comment", "no override"),
                approver.token());
        assertError(blocked, HttpStatus.BAD_REQUEST, "bad_request");
        assertThat((String) blocked.getBody().get("message")).contains("expiresAt must be in the future");
        assertThat(applicationStatus(application4)).isEqualTo("PENDING");
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_grant where application_id = ?", application4))
                .isZero();
        // A past override is also rejected.
        assertError(post(restTemplate, "/api/v1/market/applications/" + application4 + "/approve",
                mapOf("expiresAt", OffsetDateTime.now(ZoneOffset.UTC).minusHours(1).toString()),
                approver.token()), HttpStatus.BAD_REQUEST, "bad_request");
        assertThat(applicationStatus(application4)).isEqualTo("PENDING");
        // A future override succeeds.
        OffsetDateTime futureOverride = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3)
                .truncatedTo(ChronoUnit.SECONDS);
        ResponseEntity<Map<String, Object>> approved4 = post(
                restTemplate,
                "/api/v1/market/applications/" + application4 + "/approve",
                mapOf("expiresAt", futureOverride.toString()),
                approver.token());
        assertThat(approved4.getStatusCode()).as("approve elapsed override: %s", approved4.getBody())
                .isEqualTo(HttpStatus.OK);
        UUID grant4 = uuidOf(approved4, "grantId");
        assertThat(Instant.parse((String) grantById(consumer.token(), grant4).get("expiresAt")))
                .isEqualTo(futureOverride.toInstant());

        // --- list, filters and isolation ---------------------------------------
        ResponseEntity<Map<String, Object>> allMine = get(
                restTemplate, "/api/v1/market/grants/mine?status=ACTIVE&size=200", consumer.token());
        assertThat(total(allMine)).isEqualTo(4L);
        assertThat(items(allMine)).allSatisfy(row -> assertThat(row).containsEntry("status", "ACTIVE"));
        assertThat(total(get(restTemplate, "/api/v1/market/grants/mine?status=REVOKED", consumer.token())))
                .isZero();
        assertThat(total(get(restTemplate, "/api/v1/market/grants/mine?status=EXPIRED", consumer.token())))
                .isZero();
        assertError(get(restTemplate, "/api/v1/market/grants/mine?status=UNKNOWN", consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/market/grants/mine?page=0", consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        MarketActor other = actor("market:grant:read");
        assertThat(total(get(restTemplate, "/api/v1/market/grants/mine", other.token()))).isZero();
        assertThat(get(restTemplate, "/api/v1/market/grants/mine", other.token()).getBody()
                .get("items")).isEqualTo(List.of());

        // --- audit closure -----------------------------------------------------
        List<Map<String, Object>> consumerAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username());
        assertThat(consumerAudits.stream()
                .filter(row -> "MKT_APPLICATION_CREATE".equals(row.get("action"))).count()).isEqualTo(4);
        List<Map<String, Object>> createAudits = consumerAudits.stream()
                .filter(row -> "MKT_APPLICATION_CREATE".equals(row.get("action")))
                .toList();
        assertThat(createAudits).allSatisfy(row -> {
            assertThat(row).containsEntry("result", "success").containsEntry("resource_type", "application");
            String detail = (String) row.get("detail");
            assertThat(detail).contains("productId=" + product.id()).doesNotContain(purpose);
        });
        List<Map<String, Object>> approveAudits = MarketTestSupport.auditRows(
                jdbcTemplate, approver.username(), "MKT_APPLICATION_APPROVE", "success");
        assertThat(approveAudits).hasSize(4);
        assertThat(approveAudits.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("grantId=" + grant1)
                        && detail.contains("expiresAt=" + requested.toInstant()))
                .anyMatch(detail -> detail.contains("grantId=" + grant2)
                        && detail.contains("expiresAt=" + override.toInstant()));
        List<Map<String, Object>> grantCreateAudits = MarketTestSupport.auditRows(
                jdbcTemplate, approver.username(), "MKT_GRANT_CREATE", "success");
        assertThat(grantCreateAudits).hasSize(4);
        assertThat(grantCreateAudits).allSatisfy(row -> {
            assertThat(row).containsEntry("resource_type", "grant");
            assertThat((String) row.get("detail")).contains("subjectType=USER")
                    .contains("subjectId=" + consumer.username());
        });
        assertThat(MarketTestSupport.count(
                jdbcTemplate,
                "select count(*) from mkt_product_grant where product_id = ? and subject_id = ?",
                product.id(), consumer.username())).isEqualTo(4L);
        // One grant per application at most (unique application_id).
        assertThat(MarketTestSupport.count(
                jdbcTemplate,
                "select count(*) from mkt_product_grant g join mkt_product_application a"
                        + " on a.id = g.application_id where a.product_id = ? and a.status = 'APPROVED'",
                product.id())).isEqualTo(4L);
    }

    @Test
    void cancelRejectDuplicateAndSelfApprovalRules() {
        PublishedProduct product = publishProduct(
                "market-apps", List.of(fieldIds.get("id"), fieldIds.get("customer_name")));
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        MarketActor secondConsumer = actor(
                "market:product:read",
                "market:request:create",
                "market:request:read",
                "market:request:cancel",
                "market:grant:read");

        // --- duplicate pending protection --------------------------------------
        UUID first = apply(consumer, product.id(), "first usage", null);
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "second pending"), consumer.token()),
                HttpStatus.CONFLICT, "conflict");
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_application where product_id = ? and applicant = ?",
                product.id(), consumer.username())).isEqualTo(1L);
        // Another user may still apply for the same product.
        UUID secondUsersApplication = apply(secondConsumer, product.id(), "other user's usage", null);

        // --- rejecting someone else's application ------------------------------
        ResponseEntity<Map<String, Object>> rejected = post(
                restTemplate,
                "/api/v1/market/applications/" + secondUsersApplication + "/reject",
                mapOf("comment", "not enough justification"),
                approver.token());
        assertThat(rejected.getStatusCode()).as("reject: %s", rejected.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(rejected.getBody())
                .containsEntry("status", "REJECTED")
                .containsEntry("reviewer", approver.username())
                .containsEntry("reviewComment", "not enough justification");
        assertThat(rejected.getBody().get("reviewedAt")).isNotNull();
        assertThat(rejected.getBody().get("grantId")).isNull();
        assertThat(applicationStatus(secondUsersApplication)).isEqualTo("REJECTED");
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_grant where application_id = ?",
                secondUsersApplication)).isZero();
        // Rejected applications cannot be approved, rejected again or cancelled.
        assertError(post(restTemplate, "/api/v1/market/applications/" + secondUsersApplication + "/approve",
                mapOf(), approver.token()), HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/applications/" + secondUsersApplication + "/reject",
                mapOf(), approver.token()), HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/applications/" + secondUsersApplication + "/cancel",
                null, secondConsumer.token()), HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/applications/" + secondUsersApplication + "/approve",
                mapOf(), approver.token()), HttpStatus.CONFLICT, "conflict");

        // --- applicant cancels own PENDING application -------------------------
        assertError(post(restTemplate, "/api/v1/market/applications/" + first + "/cancel", null,
                secondConsumer.token()), HttpStatus.FORBIDDEN, "forbidden");
        ResponseEntity<Map<String, Object>> cancelled = post(
                restTemplate, "/api/v1/market/applications/" + first + "/cancel", null, consumer.token());
        assertThat(cancelled.getStatusCode()).as("cancel: %s", cancelled.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(cancelled.getBody()).containsEntry("status", "CANCELLED");
        assertThat(cancelled.getBody().get("grantId")).isNull();
        assertError(post(restTemplate, "/api/v1/market/applications/" + first + "/cancel", null,
                consumer.token()), HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/applications/" + first + "/approve",
                mapOf(), approver.token()), HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/applications/" + first + "/reject",
                mapOf(), approver.token()), HttpStatus.CONFLICT, "conflict");
        // After cancelling, the same user may apply again.
        UUID reapplied = apply(consumer, product.id(), "re-applied usage", null);
        assertThat(reapplied).isNotEqualTo(first);
        assertThat(applicationStatus(reapplied)).isEqualTo("PENDING");

        // --- self approval / rejection are forbidden ----------------------------
        MarketActor selfReviewer = actor(
                "market:request:create",
                "market:request:read",
                "market:request:approve",
                "market:request:reject");
        UUID ownApplication = apply(selfReviewer, product.id(), "self service usage", null);
        ResponseEntity<Map<String, Object>> selfApprove = post(
                restTemplate,
                "/api/v1/market/applications/" + ownApplication + "/approve",
                mapOf("comment", "approve myself"),
                selfReviewer.token());
        assertError(selfApprove, HttpStatus.CONFLICT, "conflict");
        assertThat((String) selfApprove.getBody().get("message")).contains("own application");
        assertThat(applicationStatus(ownApplication)).isEqualTo("PENDING");
        ResponseEntity<Map<String, Object>> selfReject = post(
                restTemplate,
                "/api/v1/market/applications/" + ownApplication + "/reject",
                mapOf("comment", "reject myself"),
                selfReviewer.token());
        assertError(selfReject, HttpStatus.CONFLICT, "conflict");
        assertThat(applicationStatus(ownApplication)).isEqualTo("PENDING");
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_grant where application_id = ?",
                ownApplication)).isZero();
        // Another approver can approve it.
        ResponseEntity<Map<String, Object>> approvedByOther = post(
                restTemplate,
                "/api/v1/market/applications/" + ownApplication + "/approve",
                mapOf("comment", "independent approval"),
                approver.token());
        assertThat(approvedByOther.getStatusCode()).as("other approval: %s", approvedByOther.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(approvedByOther.getBody()).containsEntry("status", "APPROVED");
        assertThat(uuidOf(approvedByOther, "grantId")).isNotNull();

        // --- review queue: permissions, filters, pagination ---------------------
        assertError(get(restTemplate, "/api/v1/market/applications", consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        ResponseEntity<Map<String, Object>> queue = get(
                restTemplate, "/api/v1/market/applications?size=200", approver.token());
        assertThat(queue.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> queueItems = items(queue);
        assertThat(queueItems.stream().map(row -> row.get("id")).toList())
                .contains(first.toString(), secondUsersApplication.toString(), reapplied.toString(),
                        ownApplication.toString());
        assertThat(queueItems).allSatisfy(row -> {
            assertThat(row).containsKeys("productId", "productCode", "productName", "productStatus",
                    "applicant", "purpose", "status", "createdAt", "updatedAt");
        });
        ResponseEntity<Map<String, Object>> pendingQueue = get(
                restTemplate, "/api/v1/market/applications?status=PENDING", approver.token());
        assertThat(items(pendingQueue)).allSatisfy(row -> assertThat(row).containsEntry("status", "PENDING"));
        assertThat(items(pendingQueue).stream().map(row -> row.get("id")).toList())
                .contains(reapplied.toString())
                .doesNotContain(first.toString(), secondUsersApplication.toString(),
                        ownApplication.toString());
        ResponseEntity<Map<String, Object>> rejectedQueue = get(
                restTemplate, "/api/v1/market/applications?status=REJECTED&productId=" + product.id(),
                approver.token());
        assertThat(total(rejectedQueue)).isEqualTo(1L);
        assertThat(items(rejectedQueue).get(0)).containsEntry("id", secondUsersApplication.toString());
        assertError(get(restTemplate, "/api/v1/market/applications?status=UNKNOWN", approver.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/market/applications?page=0", approver.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        ResponseEntity<Map<String, Object>> queuePage = get(
                restTemplate, "/api/v1/market/applications?page=1&size=1", approver.token());
        assertThat(queuePage.getBody())
                .containsEntry("page", 1)
                .containsEntry("size", 1);
        assertThat(items(queuePage)).hasSize(1);
        assertThat(total(queuePage)).isGreaterThanOrEqualTo(4L);

        // Mine: only the caller's applications and optional status filter.
        ResponseEntity<Map<String, Object>> mine = get(
                restTemplate, "/api/v1/market/applications/mine?size=200", consumer.token());
        assertThat(mine.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(mine).stream().map(row -> row.get("id")).toList())
                .contains(first.toString(), reapplied.toString())
                .doesNotContain(secondUsersApplication.toString(), ownApplication.toString());
        assertThat(items(mine)).allSatisfy(row ->
                assertThat(row).containsEntry("applicant", consumer.username()));
        ResponseEntity<Map<String, Object>> mineCancelled = get(
                restTemplate, "/api/v1/market/applications/mine?status=CANCELLED", consumer.token());
        assertThat(total(mineCancelled)).isEqualTo(1L);
        assertThat(items(mineCancelled).get(0)).containsEntry("id", first.toString());
        assertThat(total(get(restTemplate, "/api/v1/market/applications/mine?status=PENDING",
                consumer.token()))).isEqualTo(1L);
        assertError(get(restTemplate, "/api/v1/market/applications/mine?status=UNKNOWN",
                consumer.token()), HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/market/applications/mine?page=0", consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        ResponseEntity<Map<String, Object>> otherMine = get(
                restTemplate, "/api/v1/market/applications/mine", secondConsumer.token());
        assertThat(items(otherMine)).allSatisfy(row ->
                assertThat(row).containsEntry("applicant", secondConsumer.username()));

        // --- product state gates and request validation -------------------------
        UUID draftProduct = createDraftProduct(adminToken, unique("market-draft"),
                List.of(fieldIds.get("id")), "API");
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", draftProduct, "purpose", "draft product"), consumer.token()),
                HttpStatus.CONFLICT, "conflict");
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", UUID.randomUUID(), "purpose", "unknown product"), consumer.token()),
                HttpStatus.NOT_FOUND, "not_found");
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("purpose", "missing product"), consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id()), consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "p".repeat(1025)), consumer.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "past expiry",
                        "requestedExpiresAt", OffsetDateTime.now(ZoneOffset.UTC).minusHours(1).toString()),
                consumer.token()), HttpStatus.BAD_REQUEST, "bad_request");

        // A product taken offline after an application was created cannot be approved.
        PublishedProduct secondProduct = publishProduct(
                "market-offline", List.of(fieldIds.get("id")), "API");
        UUID pendingForOffline = apply(consumer, secondProduct.id(), "product will go offline", null);
        offlineProduct(adminToken, secondProduct.id());
        ResponseEntity<Map<String, Object>> approvalAfterOffline = post(
                restTemplate,
                "/api/v1/market/applications/" + pendingForOffline + "/approve",
                mapOf("comment", "too late"),
                approver.token());
        assertError(approvalAfterOffline, HttpStatus.CONFLICT, "conflict");
        assertThat((String) approvalAfterOffline.getBody().get("message")).contains("no longer published");
        assertThat(applicationStatus(pendingForOffline)).isEqualTo("PENDING");
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_grant where application_id = ?",
                pendingForOffline)).isZero();
        // It can still be rejected, closing the queue entry.
        ResponseEntity<Map<String, Object>> rejectedAfterOffline = post(
                restTemplate,
                "/api/v1/market/applications/" + pendingForOffline + "/reject",
                mapOf("comment", "product offline"), approver.token());
        assertThat(rejectedAfterOffline.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rejectedAfterOffline.getBody()).containsEntry("status", "REJECTED");
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", secondProduct.id(), "purpose", "offline product"), consumer.token()),
                HttpStatus.CONFLICT, "conflict");

        // --- audit closure -------------------------------------------------------
        List<Map<String, Object>> consumerAudits = MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username());
        assertThat(consumerAudits.stream()
                .filter(row -> "MKT_APPLICATION_CREATE".equals(row.get("action"))).count()).isEqualTo(3);
        assertThat(MarketTestSupport.auditRows(
                jdbcTemplate, consumer.username(), "MKT_APPLICATION_CANCEL", "success")).hasSize(1);
        List<Map<String, Object>> rejectAudits = MarketTestSupport.auditRows(
                jdbcTemplate, approver.username(), "MKT_APPLICATION_REJECT", "success");
        assertThat(rejectAudits).hasSize(2);
        assertThat(rejectAudits.stream().map(row -> (String) row.get("detail")).toList())
                .anyMatch(detail -> detail.contains("applicant=" + secondConsumer.username()))
                .anyMatch(detail -> detail.contains("applicant=" + consumer.username()));
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, approver.username(), "MKT_GRANT_CREATE", "success"))
                .hasSize(1);
    }

    @Test
    void grantRevocationExpiryAndVisibilityAndPermissions() {
        PublishedProduct product = publishProduct(
                "market-grant", List.of(fieldIds.get("id"), fieldIds.get("customer_name")));
        MarketActor consumer = consumer();
        MarketActor approver = approver();
        MarketActor secondConsumer = actor(
                "market:product:read",
                "market:request:create",
                "market:request:read",
                "market:grant:read");
        GrantFixture first = grantFor(product.id(), consumer, approver);
        GrantFixture second = grantFor(product.id(), secondConsumer, approver);

        // --- mine is scoped to the caller --------------------------------------
        ResponseEntity<Map<String, Object>> mine = get(
                restTemplate, "/api/v1/market/grants/mine", consumer.token());
        assertThat(total(mine)).isEqualTo(1L);
        assertThat(items(mine).get(0)).containsEntry("id", first.grantId().toString());
        ResponseEntity<Map<String, Object>> otherMine = get(
                restTemplate, "/api/v1/market/grants/mine", secondConsumer.token());
        assertThat(total(otherMine)).isEqualTo(1L);
        assertThat(items(otherMine).get(0)).containsEntry("id", second.grantId().toString());

        // --- all-grants permission: revoke, approve or ADMIN only --------------
        assertError(get(restTemplate, "/api/v1/market/grants", consumer.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        MarketActor readOnly = actor("market:grant:read");
        assertError(get(restTemplate, "/api/v1/market/grants", readOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        MarketActor reviewerOnly = actor("market:product:review");
        assertError(get(restTemplate, "/api/v1/market/grants", reviewerOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        MarketActor approverOnly = actor("market:request:approve");
        ResponseEntity<Map<String, Object>> allAsApprover = get(
                restTemplate, "/api/v1/market/grants?size=200", approverOnly.token());
        assertThat(allAsApprover.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(allAsApprover).stream().map(row -> row.get("id")).toList())
                .contains(first.grantId().toString(), second.grantId().toString());
        MarketActor revokerOnly = actor("market:grant:revoke");
        ResponseEntity<Map<String, Object>> allAsRevoker = get(
                restTemplate, "/api/v1/market/grants?size=200", revokerOnly.token());
        assertThat(allAsRevoker.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(total(allAsRevoker)).isGreaterThanOrEqualTo(2L);
        ResponseEntity<Map<String, Object>> allAsAdmin = get(
                restTemplate, "/api/v1/market/grants?size=200", adminToken);
        assertThat(allAsAdmin.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(items(allAsAdmin).stream().map(row -> row.get("id")).toList())
                .contains(first.grantId().toString(), second.grantId().toString());
        assertError(get(restTemplate, "/api/v1/market/grants", null),
                HttpStatus.UNAUTHORIZED, "unauthorized");

        // --- revoke requires market:grant:revoke and only ACTIVE grants --------
        assertError(post(restTemplate, "/api/v1/market/grants/" + first.grantId() + "/revoke", null,
                consumer.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/grants/" + first.grantId() + "/revoke", null,
                readOnly.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/grants/" + first.grantId() + "/revoke", null,
                approverOnly.token()), HttpStatus.FORBIDDEN, "forbidden");
        ResponseEntity<Map<String, Object>> revoked = post(
                restTemplate, "/api/v1/market/grants/" + first.grantId() + "/revoke", null,
                revokerOnly.token());
        assertThat(revoked.getStatusCode()).as("revoke: %s", revoked.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(revoked.getBody())
                .containsEntry("id", first.grantId().toString())
                .containsEntry("productId", product.id().toString())
                .containsEntry("applicationId", first.applicationId().toString())
                .containsEntry("subjectType", "USER")
                .containsEntry("subjectId", consumer.username())
                .containsEntry("status", "REVOKED")
                .containsEntry("grantedBy", approver.username())
                .containsEntry("revokedBy", revokerOnly.username());
        assertThat(revoked.getBody().get("revokedAt")).isNotNull();
        assertThat(revoked.getBody().get("createdAt")).isNotNull();
        // Revoking again is a conflict; an already revoked grant cannot be re-activated.
        assertError(post(restTemplate, "/api/v1/market/grants/" + first.grantId() + "/revoke", null,
                revokerOnly.token()), HttpStatus.CONFLICT, "conflict");
        ResponseEntity<Map<String, Object>> mineAfterRevoke = get(
                restTemplate, "/api/v1/market/grants/mine", consumer.token());
        assertThat(items(mineAfterRevoke).get(0)).containsEntry("status", "REVOKED");
        assertThat(total(get(restTemplate, "/api/v1/market/grants/mine?status=REVOKED", consumer.token())))
                .isEqualTo(1L);
        assertThat(total(get(restTemplate, "/api/v1/market/grants/mine?status=ACTIVE", consumer.token())))
                .isZero();

        // --- expiry is derived on read; expired grants are not revocable -------
        expireGrant(second.grantId());
        ResponseEntity<Map<String, Object>> mineExpired = get(
                restTemplate, "/api/v1/market/grants/mine", secondConsumer.token());
        assertThat(total(mineExpired)).isEqualTo(1L);
        Map<String, Object> expiredGrant = items(mineExpired).get(0);
        assertThat(expiredGrant)
                .containsEntry("id", second.grantId().toString())
                .containsEntry("status", "EXPIRED");
        assertThat(expiredGrant.get("revokedAt")).isNull();
        assertThat(expiredGrant.get("revokedBy")).isNull();
        assertThat(total(get(restTemplate, "/api/v1/market/grants/mine?status=EXPIRED",
                secondConsumer.token()))).isEqualTo(1L);
        assertThat(total(get(restTemplate, "/api/v1/market/grants/mine?status=ACTIVE",
                secondConsumer.token()))).isZero();
        ResponseEntity<Map<String, Object>> expiredInAll = get(
                restTemplate, "/api/v1/market/grants?status=EXPIRED&size=200", revokerOnly.token());
        assertThat(items(expiredInAll).stream().map(row -> row.get("id")).toList())
                .contains(second.grantId().toString());
        assertThat(items(expiredInAll)).allSatisfy(row -> assertThat(row).containsEntry("status", "EXPIRED"));
        ResponseEntity<Map<String, Object>> revokedInAll = get(
                restTemplate, "/api/v1/market/grants?status=REVOKED&size=200", revokerOnly.token());
        assertThat(items(revokedInAll).stream().map(row -> row.get("id")).toList())
                .contains(first.grantId().toString());
        ResponseEntity<Map<String, Object>> activeInAll = get(
                restTemplate, "/api/v1/market/grants?status=ACTIVE&size=200", revokerOnly.token());
        assertThat(items(activeInAll).stream().map(row -> row.get("id")).toList())
                .doesNotContain(first.grantId().toString(), second.grantId().toString());
        // Stored status stays ACTIVE for the expired grant; only the view says EXPIRED.
        assertThat(jdbcTemplate.queryForObject(
                "select status from mkt_product_grant where id = ?", String.class, second.grantId()))
                .isEqualTo("ACTIVE");
        ResponseEntity<Map<String, Object>> revokeExpired = post(
                restTemplate, "/api/v1/market/grants/" + second.grantId() + "/revoke", null,
                revokerOnly.token());
        assertError(revokeExpired, HttpStatus.CONFLICT, "conflict");
        assertThat((String) revokeExpired.getBody().get("message")).contains("expired");
        assertThat(jdbcTemplate.queryForObject(
                "select status from mkt_product_grant where id = ?", String.class, second.grantId()))
                .isEqualTo("ACTIVE");
        assertError(post(restTemplate, "/api/v1/market/grants/" + UUID.randomUUID() + "/revoke", null,
                revokerOnly.token()), HttpStatus.NOT_FOUND, "not_found");
        assertError(get(restTemplate, "/api/v1/market/grants?status=UNKNOWN", revokerOnly.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        assertError(get(restTemplate, "/api/v1/market/grants?page=0", revokerOnly.token()),
                HttpStatus.BAD_REQUEST, "bad_request");
        ResponseEntity<Map<String, Object>> allPage = get(
                restTemplate, "/api/v1/market/grants?page=1&size=1", revokerOnly.token());
        assertThat(allPage.getBody()).containsEntry("page", 1).containsEntry("size", 1);
        assertThat(items(allPage)).hasSize(1);

        // --- audit --------------------------------------------------------------
        List<Map<String, Object>> revokeAudits = MarketTestSupport.auditRows(
                jdbcTemplate, revokerOnly.username(), "MKT_GRANT_REVOKE", "success");
        assertThat(revokeAudits).hasSize(1);
        assertThat(revokeAudits.get(0)).containsEntry("resource_type", "grant")
                .containsEntry("resource_id", first.grantId().toString());
        String revokeDetail = (String) revokeAudits.get(0).get("detail");
        assertThat(revokeDetail).contains("applicationId=" + first.applicationId())
                .contains("productId=" + product.id())
                .contains("subjectId=" + consumer.username())
                .contains("status=REVOKED");
        assertThat(MarketTestSupport.auditRows(
                jdbcTemplate, approver.username(), "MKT_GRANT_CREATE", "success")).hasSize(2);
        // No grant row is lost or duplicated by the read-time status derivation.
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_grant where product_id = ?", product.id()))
                .isEqualTo(2L);
    }

    @Test
    void applicationAndGrantPermissionBoundaries() {
        PublishedProduct product = publishProduct(
                "market-apip", List.of(fieldIds.get("id"), fieldIds.get("customer_name")));
        MarketActor consumer = consumer();

        // request:read caller can only read own applications.
        MarketActor reader = actor("market:request:read");
        assertThat(get(restTemplate, "/api/v1/market/applications/mine", reader.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(MarketTestSupport.auditRows(jdbcTemplate, reader.username()).stream()
                .filter(row -> String.valueOf(row.get("action")).startsWith("MKT_"))
                .toList()).isEmpty();
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "not allowed"), reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(get(restTemplate, "/api/v1/market/applications", reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(get(restTemplate, "/api/v1/market/grants", reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(get(restTemplate, "/api/v1/market/grants/mine", reader.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/applications/" + UUID.randomUUID() + "/cancel", null,
                reader.token()), HttpStatus.FORBIDDEN, "forbidden");

        // A creator-only caller lacks read/approve/queue permissions.
        MarketActor creatorOnly = actor("market:request:create");
        UUID ownApplication = uuidOf(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "creator only"), creatorOnly.token()), "id");
        assertError(get(restTemplate, "/api/v1/market/applications/mine", creatorOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(get(restTemplate, "/api/v1/market/applications", creatorOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/applications/" + ownApplication + "/cancel", null,
                creatorOnly.token()), HttpStatus.FORBIDDEN, "forbidden");

        // approve-only caller sees the queue and can approve, but cannot reject
        // or create; reject-only caller cannot read the queue but can reject.
        MarketActor approveOnly = actor("market:request:approve");
        assertThat(get(restTemplate, "/api/v1/market/applications", approveOnly.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "approve only"), approveOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/applications/" + ownApplication + "/reject",
                mapOf(), approveOnly.token()), HttpStatus.FORBIDDEN, "forbidden");
        MarketActor rejectOnly = actor("market:request:reject");
        assertError(get(restTemplate, "/api/v1/market/applications", rejectOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        ResponseEntity<Map<String, Object>> rejectedByRejectOnly = post(
                restTemplate,
                "/api/v1/market/applications/" + ownApplication + "/reject",
                mapOf("comment", "reject-only authority"),
                rejectOnly.token());
        assertThat(rejectedByRejectOnly.getStatusCode()).as("reject-only: %s", rejectedByRejectOnly.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(rejectedByRejectOnly.getBody())
                .containsEntry("status", "REJECTED")
                .containsEntry("reviewer", rejectOnly.username());

        // cancel-only caller cannot create, and cannot cancel someone else's application.
        UUID consumersApplication = apply(consumer, product.id(), "consumer cancellation target", null);
        MarketActor cancelOnly = actor("market:request:cancel");
        assertError(post(restTemplate, "/api/v1/market/applications/" + consumersApplication + "/cancel", null,
                cancelOnly.token()), HttpStatus.FORBIDDEN, "forbidden");
        assertError(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "cancel only"), cancelOnly.token()),
                HttpStatus.FORBIDDEN, "forbidden");
        ResponseEntity<Map<String, Object>> cancelled = post(
                restTemplate, "/api/v1/market/applications/" + consumersApplication + "/cancel", null,
                consumer.token());
        assertThat(cancelled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cancelled.getBody()).containsEntry("status", "CANCELLED");

        // An application status change to APPROVED only ever happens together
        // with a grant; rejected/cancelled applications never expose a grantId.
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_application where product_id = ?"
                        + " and status = 'APPROVED'", product.id())).isZero();
        assertThat(MarketTestSupport.count(
                jdbcTemplate, "select count(*) from mkt_product_application a join mkt_product_grant g"
                        + " on g.application_id = a.id where a.product_id = ?", product.id())).isZero();

        // Unauthenticated access is 401 for the whole application/grant surface.
        assertThat(get(restTemplate, "/api/v1/market/applications/mine", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(restTemplate, "/api/v1/market/applications", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(post(restTemplate, "/api/v1/market/applications",
                mapOf("productId", product.id(), "purpose", "anon"), null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(restTemplate, "/api/v1/market/grants/mine", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get(restTemplate, "/api/v1/market/grants", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(post(restTemplate, "/api/v1/market/grants/" + UUID.randomUUID() + "/revoke", null, null)
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private UUID apply(MarketActor applicant, UUID productId, String purpose, String requestedExpiresAt) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("productId", productId);
        body.put("purpose", purpose);
        if (requestedExpiresAt != null) {
            body.put("requestedExpiresAt", requestedExpiresAt);
        }
        ResponseEntity<Map<String, Object>> applied = post(
                restTemplate, "/api/v1/market/applications", body, applicant.token());
        assertThat(applied.getStatusCode()).as("apply: %s", applied.getBody())
                .isEqualTo(HttpStatus.CREATED);
        return uuidOf(applied, "id");
    }

    private String applicationStatus(UUID applicationId) {
        List<String> statuses = jdbcTemplate.queryForList(
                "select status from mkt_product_application where id = ?", String.class, applicationId);
        assertThat(statuses).as("application %s", applicationId).hasSize(1);
        return statuses.get(0);
    }

    private Map<String, Object> grantById(String token, UUID grantId) {
        ResponseEntity<Map<String, Object>> mine = get(
                restTemplate, "/api/v1/market/grants/mine?size=200", token);
        assertThat(mine.getStatusCode()).isEqualTo(HttpStatus.OK);
        return items(mine).stream()
                .filter(row -> grantId.toString().equals(row.get("id")))
                .findFirst()
                .orElseThrow();
    }
}
