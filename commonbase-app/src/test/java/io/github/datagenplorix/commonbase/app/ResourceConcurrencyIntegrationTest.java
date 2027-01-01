package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.delete;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.put;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * M3 resource-tree concurrency: structure changes are serialized with a
 * transaction-scoped PostgreSQL advisory lock before any node is read, so two
 * concurrent parent updates (A.parent=B and B.parent=A) cannot both pass the
 * ancestor validation and commit a cycle.
 */
@Phase2IntegrationTest
class ResourceConcurrencyIntegrationTest extends Phase2ApiTestBase {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void concurrentParentUpdatesCannotCreateACycle() throws Exception {
        String adminToken = adminToken(restTemplate);
        String codeA = unique("race:resource:a");
        String codeB = unique("race:resource:b");
        long idA = createResource(adminToken, codeA);
        long idB = createResource(adminToken, codeB);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            Future<ResponseEntity<Map<String, Object>>> updateA = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return put(restTemplate, "/api/v1/system/resources/" + idA,
                        resourceBody(codeA, "Race Resource A", idB), adminToken);
            });
            Future<ResponseEntity<Map<String, Object>>> updateB = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return put(restTemplate, "/api/v1/system/resources/" + idB,
                        resourceBody(codeB, "Race Resource B", idA), adminToken);
            });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            ResponseEntity<Map<String, Object>> responseA = updateA.get(30, TimeUnit.SECONDS);
            ResponseEntity<Map<String, Object>> responseB = updateB.get(30, TimeUnit.SECONDS);
            List<ResponseEntity<Map<String, Object>>> responses = List.of(responseA, responseB);
            long successes = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.OK).count();
            long rejected = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.BAD_REQUEST).count();
            assertThat(successes)
                    .as("exactly one parent update must win: %s", statuses(responses))
                    .isEqualTo(1L);
            assertThat(rejected)
                    .as("the second update must be rejected as a cycle: %s", statuses(responses))
                    .isEqualTo(1L);
            ResponseEntity<Map<String, Object>> rejectedResponse = responses.stream()
                    .filter(r -> r.getStatusCode() == HttpStatus.BAD_REQUEST)
                    .findFirst()
                    .orElseThrow();
            assertThat(rejectedResponse.getBody()).containsEntry("error", "bad_request");
            assertThat(String.valueOf(rejectedResponse.getBody().get("message"))).containsIgnoringCase("cycle");

            Map<Long, Long> parentById = new HashMap<>();
            jdbcTemplate.query("select id, parent_id from sys_resource where id in (?, ?)", rs -> {
                parentById.put(rs.getLong("id"), rs.getObject("parent_id", Long.class));
            }, idA, idB);
            boolean aUnderB = Long.valueOf(idB).equals(parentById.get(idA));
            boolean bUnderA = Long.valueOf(idA).equals(parentById.get(idB));
            assertThat(aUnderB ^ bUnderA)
                    .as("exactly one parent edge may remain (A.parent=B=%s, B.parent=A=%s)", aUnderB, bUnderA)
                    .isTrue();
        } finally {
            pool.shutdownNow();
            deleteResourceTree(adminToken, idA, idB);
        }
    }

    private long createResource(String token, String code) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/resources",
                resourceBody(code, "Race Resource", null),
                token);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return idOf(created);
    }

    private void deleteResourceTree(String token, long idA, long idB) {
        Map<Long, Long> parentById = new HashMap<>();
        jdbcTemplate.query("select id, parent_id from sys_resource where id in (?, ?)", rs -> {
            parentById.put(rs.getLong("id"), rs.getObject("parent_id", Long.class));
        }, idA, idB);
        long first = idA;
        long second = idB;
        if (Long.valueOf(idA).equals(parentById.get(idB))) {
            first = idB;
            second = idA;
        }
        delete(restTemplate, "/api/v1/system/resources/" + first, token);
        delete(restTemplate, "/api/v1/system/resources/" + second, token);
    }

    private static Map<String, Object> resourceBody(String code, String name, Long parentId) {
        Map<String, Object> body = new HashMap<>();
        body.put("parentId", parentId);
        body.put("code", code);
        body.put("name", name);
        body.put("type", "API");
        body.put("path", null);
        body.put("method", "GET");
        body.put("sortOrder", 0);
        body.put("enabled", true);
        return body;
    }

    private static List<HttpStatus> statuses(List<ResponseEntity<Map<String, Object>>> responses) {
        return responses.stream().map(r -> HttpStatus.valueOf(r.getStatusCode().value())).toList();
    }
}
