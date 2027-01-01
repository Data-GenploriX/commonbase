package io.github.datagenplorix.commonbase.governance.source;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;

import io.github.datagenplorix.commonbase.app.CommonbaseApplication;

/**
 * Shared Spring Boot test configuration for the Phase 4 governance
 * integration tests. It intentionally uses the same test properties as the
 * Phase 2/3 suites so all integration tests can share one application context
 * and one test database ({@code commonbase_gov_a_test} supplied through
 * {@code SPRING_DATASOURCE_URL}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
        classes = CommonbaseApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "commonbase.security.jwt.issuer=commonbase-test",
                "commonbase.security.jwt.secret=test-only-commonbase-jwt-secret-0123456789abcdef",
                "commonbase.security.jwt.ttl=PT30M",
                "commonbase.security.bootstrap.username=test-admin",
                "commonbase.security.bootstrap.password=test-password",
                "commonbase.security.bootstrap.display-name=Test Administrator",
                "commonbase.security.bootstrap.roles=ADMIN"
        })
@AutoConfigureTestRestTemplate
public @interface GovernanceIntegrationTest {
}
