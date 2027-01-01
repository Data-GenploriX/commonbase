package io.github.datagenplorix.commonbase.app;

import static io.github.datagenplorix.commonbase.app.ApiTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.get;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.idOf;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.items;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.loginAndGetToken;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.post;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.put;
import static io.github.datagenplorix.commonbase.app.ApiTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;

/**
 * H9: admin-set mutations acquire the ADMIN role row lock before reading the
 * target user, so two concurrent operations (disable one admin, demote the
 * other) can never both observe "two enabled admins" and remove the last one.
 *
 * <p>The test is deliberately not {@code @Transactional}: the two mutations
 * run as real HTTP requests in separate transactions. Setup/cleanup use SQL so
 * the shared test database (test-admin and any other admins) is restored even
 * when an assertion fails.</p>
 */
@Phase2IntegrationTest
class AdminConcurrencyIntegrationTest extends Phase2ApiTestBase {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SysRoleRepository roleRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void concurrentAdminMutationsNeverRemoveTheLastEnabledAdmin() throws Exception {
        String testAdminToken = adminToken(restTemplate);
        long adminRoleId = adminRoleId(testAdminToken);
        List<Long> preExistingEnabledAdmins = jdbcTemplate.queryForList("""
                select distinct u.id
                from sys_user u
                join sys_user_role ur on ur.user_id = u.id
                join sys_role r on r.id = ur.role_id
                where u.enabled = true and r.enabled = true and r.code = 'ADMIN'
                order by u.id
                """, Long.class);

        String usernameA = unique("race-admin-a");
        String usernameB = unique("race-admin-b");
        String password = "admin-race-pass-1";
        long idA = createAdmin(testAdminToken, usernameA, password, adminRoleId);
        long idB = createAdmin(testAdminToken, usernameB, password, adminRoleId);
        String tokenA = loginAndGetToken(restTemplate, usernameA, password);
        String tokenB = loginAndGetToken(restTemplate, usernameB, password);

        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch releaseLock = new CountDownLatch(1);
        try {
            // Make A and B the only enabled ADMIN users.
            for (Long id : preExistingEnabledAdmins) {
                if (id != idA && id != idB) {
                    jdbcTemplate.update(
                            "update sys_user set enabled = false, version = version + 1 where id = ?", id);
                }
            }
            assertThat(countEnabledAdmins()).isEqualTo(2L);

            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            CountDownLatch lockHeld = new CountDownLatch(1);
            Future<?> holder = pool.submit(() -> tx.executeWithoutResult(status -> {
                roleRepository.findByCodeForUpdate("ADMIN");
                lockHeld.countDown();
                await(releaseLock);
            }));
            assertThat(lockHeld.await(10, TimeUnit.SECONDS)).as("ADMIN role lock holder").isTrue();

            CountDownLatch start = new CountDownLatch(1);
            Future<ResponseEntity<Map<String, Object>>> disableB = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return put(
                        restTemplate,
                        "/api/v1/system/users/" + idB,
                        Map.of("displayName", "Race Admin B", "enabled", false),
                        tokenA);
            });
            Future<ResponseEntity<Map<String, Object>>> demoteA = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return put(
                        restTemplate,
                        "/api/v1/system/users/" + idA + "/roles",
                        Map.of("roleIds", List.of()),
                        tokenB);
            });
            start.countDown();
            awaitAdminRoleWaiters(2);
            releaseLock.countDown();

            ResponseEntity<Map<String, Object>> disableBResponse = disableB.get(30, TimeUnit.SECONDS);
            ResponseEntity<Map<String, Object>> demoteAResponse = demoteA.get(30, TimeUnit.SECONDS);
            List<ResponseEntity<Map<String, Object>>> responses = List.of(disableBResponse, demoteAResponse);
            long successes = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.OK).count();
            long rejected = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.BAD_REQUEST).count();
            assertThat(successes)
                    .as("exactly one mutation may succeed: %s", statuses(responses))
                    .isEqualTo(1L);
            assertThat(rejected)
                    .as("the other mutation must hit the last-admin guard: %s", statuses(responses))
                    .isEqualTo(1L);
            ResponseEntity<Map<String, Object>> rejectedResponse = responses.stream()
                    .filter(r -> r.getStatusCode() == HttpStatus.BAD_REQUEST)
                    .findFirst()
                    .orElseThrow();
            assertThat(rejectedResponse.getBody()).containsEntry("error", "bad_request");
            assertThat(String.valueOf(rejectedResponse.getBody().get("message")))
                    .contains("last enabled ADMIN");
            assertThat(countEnabledAdmins()).isEqualTo(1L);
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            releaseLock.countDown();
            pool.shutdownNow();
            restoreAdmins(preExistingEnabledAdmins, idA, idB);
        }
        assertThat(countEnabledAdmins()).isGreaterThanOrEqualTo(1L);
    }

    private long createAdmin(String token, String username, String password, long adminRoleId) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/system/users",
                Map.of("username", username, "password", password, "displayName", "Race Admin",
                        "enabled", true, "roleIds", List.of(adminRoleId)),
                token);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return idOf(created);
    }

    private long adminRoleId(String token) {
        ResponseEntity<Map<String, Object>> roles = get(restTemplate, "/api/v1/system/roles", token);
        return items(roles).stream()
                .filter(role -> "ADMIN".equals(role.get("code")))
                .map(role -> ((Number) role.get("id")).longValue())
                .findFirst()
                .orElseThrow();
    }

    private long countEnabledAdmins() {
        Long count = jdbcTemplate.queryForObject("""
                select count(distinct u.id)
                from sys_user u
                join sys_user_role ur on ur.user_id = u.id
                join sys_role r on r.id = ur.role_id
                where u.enabled = true and r.enabled = true and r.code = 'ADMIN'
                """, Long.class);
        return count == null ? 0L : count;
    }

    private void awaitAdminRoleWaiters(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        int observed = 0;
        while (System.currentTimeMillis() < deadline) {
            Integer waiting = jdbcTemplate.queryForObject("""
                    select count(*) from pg_stat_activity
                    where datname = current_database()
                      and wait_event_type = 'Lock'
                      and query ilike '%sys_role%'
                    """, Integer.class);
            observed = waiting == null ? 0 : waiting;
            if (observed >= expected) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError(
                "timed out waiting for " + expected + " requests blocked on the ADMIN role lock; observed " + observed);
    }

    private void restoreAdmins(List<Long> preExistingEnabledAdmins, long idA, long idB) {
        for (Long id : preExistingEnabledAdmins) {
            jdbcTemplate.update(
                    "update sys_user set enabled = true, version = version + 1 where id = ?", id);
        }
        jdbcTemplate.update(
                "update sys_user set enabled = false, version = version + 1 where id in (?, ?)", idA, idB);
    }

    private static List<HttpStatus> statuses(List<ResponseEntity<Map<String, Object>>> responses) {
        return responses.stream().map(r -> HttpStatus.valueOf(r.getStatusCode().value())).toList();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting for latch");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }
}
