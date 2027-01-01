package io.github.datagenplorix.commonbase.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.source.PasswordCipher;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.policy.ResourceRef;

/**
 * Fixture shared by the query engine integration tests: a commented sample
 * schema, a real PostgreSQL data source registered in {@code gov_data_source},
 * a unique test user and helpers to create policies and inspect audit rows.
 * Everything created here is removed again in {@link #tearDownEngineFixture()}.
 */
@EngineIntegrationTest
public abstract class EngineIntegrationTestBase {

    protected static final String DATASET_PATH = "ds:engine-sample";
    protected static final String TABLE_PATH = "table:engine_sample.customers";
    protected static final String COL_ID = "col-engine-customers-id";
    protected static final String COL_NAME = "col-engine-customers-name";
    protected static final String COL_PHONE = "col-engine-customers-phone";
    protected static final String COL_EMAIL = "col-engine-customers-email";
    protected static final String COL_BALANCE = "col-engine-customers-balance";
    protected static final String COL_NOTE = "col-engine-customers-note";

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected QueryService queryService;

    @Autowired
    protected PasswordCipher passwordCipher;

    @Value("${spring.datasource.url}")
    protected String testJdbcUrl;

    @Value("${spring.datasource.username}")
    protected String testDbUsername;

    @Value("${spring.datasource.password}")
    protected String testDbPassword;

    protected String username;
    protected long userId;
    protected long sourceId;
    protected long otherSourceId;

    private final List<Long> policyIds = new ArrayList<>();
    private final List<Long> roleIds = new ArrayList<>();

    @BeforeEach
    void setUpEngineFixture() {
        EngineSampleSchema.create(jdbcTemplate);
        username = EngineTestSupport.unique("engine-user");
        userId = EngineTestSupport.insertUser(jdbcTemplate, username);
        sourceId = EngineTestSupport.createDataSource(
                jdbcTemplate, passwordCipher, "POSTGRESQL",
                testJdbcUrl, testDbUsername, testDbPassword, true);
    }

    @AfterEach
    void tearDownEngineFixture() {
        EngineSampleSchema.drop(jdbcTemplate);
        for (Long policyId : policyIds) {
            EngineTestSupport.deletePolicy(jdbcTemplate, policyId);
        }
        policyIds.clear();
        for (Long roleId : roleIds) {
            EngineTestSupport.deleteRole(jdbcTemplate, roleId);
        }
        roleIds.clear();
        EngineTestSupport.deleteDataSource(jdbcTemplate, sourceId);
        if (otherSourceId > 0) {
            EngineTestSupport.deleteDataSource(jdbcTemplate, otherSourceId);
            otherSourceId = 0;
        }
        EngineTestSupport.deleteUser(jdbcTemplate, userId, username);
    }

    protected long savePolicy(
            String subjectType,
            String subjectId,
            String columnId,
            String action,
            String effect,
            String maskType) {
        long id = EngineTestSupport.insertPolicy(
                jdbcTemplate, subjectType, subjectId, "COLUMN", columnId, action, effect, maskType);
        policyIds.add(id);
        return id;
    }

    protected long saveTablePolicy(
            String subjectType,
            String subjectId,
            String tableId,
            String action,
            String effect,
            String maskType) {
        long id = EngineTestSupport.insertPolicy(
                jdbcTemplate, subjectType, subjectId, "TABLE", tableId, action, effect, maskType);
        policyIds.add(id);
        return id;
    }

    protected long saveRole(String codePrefix) {
        long roleId = EngineTestSupport.insertRole(jdbcTemplate, EngineTestSupport.unique(codePrefix));
        roleIds.add(roleId);
        return roleId;
    }

    protected long userSubjectId() {
        return userId;
    }

    protected List<ResourceRef> columnPath(String columnId) {
        return List.of(
                new ResourceRef("DATASET", DATASET_PATH),
                new ResourceRef("TABLE", TABLE_PATH),
                new ResourceRef("COLUMN", columnId));
    }

    protected QueryColumnBinding binding(String columnId, String outputName) {
        return new QueryColumnBinding(columnId, outputName, columnPath(columnId));
    }

    protected QuerySecurityContext security(QueryAction action) {
        return new QuerySecurityContext(username, action);
    }

    protected AuditContext auditContext() {
        return new AuditContext(username, "127.0.0.1", "engine-req-" + UUID.randomUUID(), false);
    }

    protected List<EngineTestSupport.AuditRow> audits() {
        return EngineTestSupport.audits(jdbcTemplate, username);
    }

    protected List<EngineTestSupport.AuditRow> auditsFor(QueryAction action, String result) {
        return audits().stream()
                .filter(row -> action.name().equals(row.action()) && result.equals(row.result()))
                .toList();
    }
}
