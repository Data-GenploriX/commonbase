package io.github.datagenplorix.commonbase.governance.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;

import io.github.datagenplorix.commonbase.app.CommonbaseApplication;

/**
 * Shared Spring Boot test configuration for the Phase 4B governance tests
 * (models, lineage, quality). It intentionally uses the same properties as the
 * Phase 2/3 integration tests so all suites can share one application context
 * and one dedicated test database ({@code commonbase_gov_b_test} supplied via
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
