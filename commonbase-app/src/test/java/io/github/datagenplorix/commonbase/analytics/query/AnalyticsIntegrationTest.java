package io.github.datagenplorix.commonbase.analytics.query;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;

import io.github.datagenplorix.commonbase.app.CommonbaseApplication;

/**
 * Shared Spring Boot test configuration for the Phase 6 analytics suites. It
 * uses the same overrides as the Phase 2-5 integration tests so all suites can
 * share one application context and one dedicated test database
 * ({@code commonbase_analytics_test} supplied through
 * {@code SPRING_DATASOURCE_URL}).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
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
public @interface AnalyticsIntegrationTest {
}
