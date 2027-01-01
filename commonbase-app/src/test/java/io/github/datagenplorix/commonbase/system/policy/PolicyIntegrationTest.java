package io.github.datagenplorix.commonbase.system.policy;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import io.github.datagenplorix.commonbase.app.CommonbaseApplication;

/**
 * Shared Spring Boot configuration for the Phase 2 policy and organization tree
 * integration tests.
 *
 * <p>The tests always use their own bootstrap administrator and JWT settings so
 * that an empty shared test database never falls back to the development
 * defaults ({@code admin}/{@code admin-dev-password}). The database itself is
 * supplied through {@code SPRING_DATASOURCE_URL}
 * (for example {@code commonbase_policy_test}).</p>
 *
 * <p>The unique Quartz scheduler name keeps this context's Quartz connection
 * providers isolated from other Spring contexts (for example the scheduler
 * tests) that live in the same JVM.</p>
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
        classes = CommonbaseApplication.class,
        properties = {
                "commonbase.security.jwt.issuer=commonbase-policy-test",
                "commonbase.security.jwt.secret=test-only-commonbase-policy-jwt-secret-0123456789abcdef",
                "commonbase.security.jwt.ttl=PT30M",
                "commonbase.security.bootstrap.username=test-admin",
                "commonbase.security.bootstrap.password=test-password",
                "commonbase.security.bootstrap.display-name=Test Administrator",
                "commonbase.security.bootstrap.roles=ADMIN",
                "spring.quartz.scheduler-name=commonbase-scheduler-policy-test"
        })
@AutoConfigureMockMvc
public @interface PolicyIntegrationTest {
}
