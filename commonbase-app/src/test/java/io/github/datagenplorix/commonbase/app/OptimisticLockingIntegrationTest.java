package io.github.datagenplorix.commonbase.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.persistence.OptimisticLockException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.datagenplorix.commonbase.system.resource.SysResource;
import io.github.datagenplorix.commonbase.system.resource.SysResourceRepository;
import io.github.datagenplorix.commonbase.system.role.SysRole;
import io.github.datagenplorix.commonbase.system.role.SysRoleRepository;
import io.github.datagenplorix.commonbase.system.user.SysUser;
import io.github.datagenplorix.commonbase.system.user.SysUserRepository;

/**
 * M3 / V13: sys_user, sys_role and sys_resource carry an optimistic-lock
 * version column. A transaction that read a row before another transaction
 * committed an update must fail with an optimistic-lock exception rather than
 * silently overwriting the newer state.
 */
@Phase2IntegrationTest
class OptimisticLockingIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private SysUserRepository userRepository;

    @Autowired
    private SysRoleRepository roleRepository;

    @Autowired
    private SysResourceRepository resourceRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void v13AddsVersionColumnsWithComments() {
        Long columns = jdbcTemplate.queryForObject("""
                select count(*)
                from information_schema.columns
                where table_schema = current_schema()
                  and table_name in ('sys_user', 'sys_role', 'sys_resource')
                  and column_name = 'version'
                  and data_type = 'bigint'
                  and is_nullable = 'NO'
                  and column_default is not null
                """, Long.class);
        assertThat(columns).isEqualTo(3L);

        Long comments = jdbcTemplate.queryForObject("""
                select count(*)
                from pg_description d
                join pg_class c on c.oid = d.objoid
                join pg_attribute a on a.attrelid = c.oid and a.attnum = d.objsubid
                where c.relname in ('sys_user', 'sys_role', 'sys_resource')
                  and a.attname = 'version'
                  and d.description is not null
                """, Long.class);
        assertThat(comments).isEqualTo(3L);
    }

    @Test
    void staleConcurrentWritesAreRejectedForUserRoleAndResource() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        AtomicReference<long[]> created = new AtomicReference<>();
        tx.executeWithoutResult(status -> {
            SysRole role = roleRepository.saveAndFlush(new SysRole(
                    "OPT_ROLE_" + suffix.toUpperCase(Locale.ROOT), "Optimistic Role", true));
            SysUser user = userRepository.saveAndFlush(new SysUser(
                    "opt-user-" + suffix, passwordEncoder.encode("valid-pass-1"), "Optimistic User", true));
            SysResource resource = new SysResource(
                    null, "opt:resource:" + suffix, "Optimistic Resource", "API");
            resource.setSortOrder(0);
            resource.setEnabled(true);
            resource = resourceRepository.saveAndFlush(resource);
            created.set(new long[] {user.getId(), role.getId(), resource.getId()});
        });
        long userId = created.get()[0];
        long roleId = created.get()[1];
        long resourceId = created.get()[2];
        try {
            assertStaleWriteRejected((loaded, freshDone) -> tx.executeWithoutResult(status -> {
                SysUser stale = userRepository.findById(userId).orElseThrow();
                loaded.countDown();
                awaitLatch(freshDone);
                stale.setDisplayName("Stale User");
                userRepository.saveAndFlush(stale);
            }), () -> tx.executeWithoutResult(status -> {
                SysUser fresh = userRepository.findById(userId).orElseThrow();
                fresh.setDisplayName("Fresh User");
                userRepository.saveAndFlush(fresh);
            }));
            assertThat(userRepository.findById(userId).orElseThrow().getDisplayName()).isEqualTo("Fresh User");

            assertStaleWriteRejected((loaded, freshDone) -> tx.executeWithoutResult(status -> {
                SysRole stale = roleRepository.findById(roleId).orElseThrow();
                loaded.countDown();
                awaitLatch(freshDone);
                stale.setName("Stale Role");
                roleRepository.saveAndFlush(stale);
            }), () -> tx.executeWithoutResult(status -> {
                SysRole fresh = roleRepository.findById(roleId).orElseThrow();
                fresh.setName("Fresh Role");
                roleRepository.saveAndFlush(fresh);
            }));
            assertThat(roleRepository.findById(roleId).orElseThrow().getName()).isEqualTo("Fresh Role");

            assertStaleWriteRejected((loaded, freshDone) -> tx.executeWithoutResult(status -> {
                SysResource stale = resourceRepository.findById(resourceId).orElseThrow();
                loaded.countDown();
                awaitLatch(freshDone);
                stale.setName("Stale Resource");
                resourceRepository.saveAndFlush(stale);
            }), () -> tx.executeWithoutResult(status -> {
                SysResource fresh = resourceRepository.findById(resourceId).orElseThrow();
                fresh.setName("Fresh Resource");
                resourceRepository.saveAndFlush(fresh);
            }));
            assertThat(resourceRepository.findById(resourceId).orElseThrow().getName())
                    .isEqualTo("Fresh Resource");
        } finally {
            tx.executeWithoutResult(status -> {
                userRepository.findById(userId).ifPresent(userRepository::delete);
                roleRepository.findById(roleId).ifPresent(roleRepository::delete);
                resourceRepository.findById(resourceId).ifPresent(resourceRepository::delete);
            });
        }
    }

    private void assertStaleWriteRejected(StaleWrite staleWrite, Runnable freshWrite) throws Exception {
        CountDownLatch loaded = new CountDownLatch(1);
        CountDownLatch freshDone = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> stale = pool.submit(() -> {
                try {
                    staleWrite.run(loaded, freshDone);
                } catch (Exception exception) {
                    throw new RuntimeException(exception);
                }
            });
            assertThat(loaded.await(10, TimeUnit.SECONDS)).as("stale writer loaded its row").isTrue();
            freshWrite.run();
            freshDone.countDown();
            Throwable failure = catchThrowable(() -> stale.get(20, TimeUnit.SECONDS));
            assertThat(failure).as("stale writer must fail").isNotNull();
            Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
            assertThat(causes(cause))
                    .anyMatch(candidate -> candidate instanceof OptimisticLockingFailureException
                            || candidate instanceof OptimisticLockException);
        } finally {
            freshDone.countDown();
            pool.shutdownNow();
        }
    }

    private static List<Throwable> causes(Throwable throwable) {
        List<Throwable> causes = new ArrayList<>();
        Throwable current = throwable;
        while (current != null && causes.size() < 10) {
            causes.add(current);
            current = current.getCause();
        }
        return causes;
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting for fresh transaction");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    @FunctionalInterface
    private interface StaleWrite {

        void run(CountDownLatch loaded, CountDownLatch freshDone) throws Exception;
    }
}
