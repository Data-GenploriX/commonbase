package io.github.datagenplorix.commonbase.scheduler.fake;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.context.annotation.Import;

import io.github.datagenplorix.commonbase.app.CommonbaseApplication;
import io.github.datagenplorix.commonbase.scheduler.contract.SchedulerBackendContractTest;

/**
 * Runs the shared backend contract against the in-memory fake backend with
 * Quartz auto-configuration excluded, proving the core semantics do not
 * depend on Quartz.
 */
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
                "commonbase.security.bootstrap.roles=ADMIN",
                "commonbase.scheduler.backend=fake",
                "spring.autoconfigure.exclude=org.springframework.boot.quartz.autoconfigure.QuartzAutoConfiguration"
        })
@AutoConfigureTestRestTemplate
@Import(FakeSchedulerBackendConfig.class)
class FakeSchedulerBackendContractTest extends SchedulerBackendContractTest {

    @Test
    void usesFakeBackend() {
        assertThat(backend.name()).isEqualTo("fake");
    }
}
