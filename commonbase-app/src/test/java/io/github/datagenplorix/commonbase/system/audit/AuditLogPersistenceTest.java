package io.github.datagenplorix.commonbase.system.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.app.Phase2IntegrationTest;

@Phase2IntegrationTest
@Transactional
class AuditLogPersistenceTest {

    @Autowired
    private AuditService auditService;

    @Autowired
    private AuditLogRepository repository;

    @Test
    void persistsEventAndTruncatesOversizedFields() {
        assertThat(auditService).isInstanceOf(DbAuditService.class);

        auditService.record(new AuditEvent(
                "actor-" + "a".repeat(200),
                "LOGIN",
                "session",
                "resource-1",
                AuditResult.SUCCESS,
                "request-1",
                "127.0.0.1",
                "detail-" + "x".repeat(2000)));

        AuditLog saved = latest();
        assertThat(saved.getAction()).isEqualTo("LOGIN");
        assertThat(saved.getActor()).hasSize(128).startsWith("actor-");
        assertThat(saved.getDetail()).hasSize(1024).startsWith("detail-");
        assertThat(saved.getResult()).isEqualTo("success");
        assertThat(saved.getResourceId()).isEqualTo("resource-1");
        assertThat(saved.getRequestId()).isEqualTo("request-1");
        assertThat(saved.getIp()).isEqualTo("127.0.0.1");
        assertThat(saved.getCreatedAt()).isNotNull();
    }

    @Test
    void nullResultBecomesFailedAndBlankActionIsRejected() {
        auditService.record(new AuditEvent("alice", "EXPORT", "dataset", "42", null, null, null, null));

        AuditLog saved = latest();
        assertThat(saved.getResult()).isEqualTo("failed");
        assertThat(saved.getActor()).isEqualTo("alice");

        assertThatThrownBy(() -> auditService.record(
                new AuditEvent("alice", "  ", null, null, AuditResult.SUCCESS, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private AuditLog latest() {
        List<AuditLog> all = repository.findAll(Sort.by(Sort.Order.desc("id")));
        return all.get(0);
    }
}
