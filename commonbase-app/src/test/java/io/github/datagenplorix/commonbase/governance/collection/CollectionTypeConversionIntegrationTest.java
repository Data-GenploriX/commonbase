package io.github.datagenplorix.commonbase.governance.collection;

import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.SOURCE_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.TARGET_SCHEMA;
import static io.github.datagenplorix.commonbase.governance.collection.CollectionTestSupport.collectionBody;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.adminToken;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.cleanupSource;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.post;
import static io.github.datagenplorix.commonbase.governance.source.GovernanceTestSupport.unique;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.datagenplorix.commonbase.governance.model.GovernanceIntegrationTest;

/**
 * Real PostgreSQL → PostgreSQL collection with the full M10 type set. This
 * exercises the explicit runtime converters (UUID, JSONB, INET, dates/times,
 * timestamptz, numeric, boolean, bytea, BIT(1)) against driver-specific
 * objects and verifies NULL preservation. Other-dialect runtime combinations
 * are covered by the opt-in real MySQL acceptance and converter planning tests.
 */
@GovernanceIntegrationTest
class CollectionTypeConversionIntegrationTest {

    private static final UUID TRACE = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${spring.datasource.url}")
    private String testJdbcUrl;

    @Value("${spring.datasource.username}")
    private String testDbUsername;

    @Value("${spring.datasource.password}")
    private String testDbPassword;

    private String adminToken;
    private long sourceId;
    private long targetSourceId;
    private final List<UUID> createdCollections = new ArrayList<>();

    @BeforeEach
    void setUp() {
        adminToken = adminToken(restTemplate);
        CollectionTestSupport.recreateSchemas(jdbcTemplate);
        sourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("type-src"), testJdbcUrl, testDbUsername, testDbPassword);
        targetSourceId = CollectionTestSupport.createJdbcSource(
                restTemplate, adminToken, unique("type-tgt"), testJdbcUrl, testDbUsername, testDbPassword);
    }

    @AfterEach
    void tearDown() {
        for (UUID collectionId : createdCollections) {
            CollectionTestSupport.cleanupCollection(jdbcTemplate, collectionId);
        }
        cleanupSource(jdbcTemplate, sourceId);
        cleanupSource(jdbcTemplate, targetSourceId);
        CollectionTestSupport.dropSchemas(jdbcTemplate);
    }

    @Test
    void postgresTypeRichRowsRoundTripThroughExplicitConvertersAndPreserveNulls() {
        jdbcTemplate.execute("CREATE TABLE " + SOURCE_SCHEMA + ".type_src ("
                + "id BIGINT NOT NULL PRIMARY KEY, name VARCHAR(64), body TEXT, payload JSONB,"
                + " trace UUID, ip INET, d DATE, t TIME, ts TIMESTAMP, tstz TIMESTAMPTZ,"
                + " amount NUMERIC(12,2), ratio DOUBLE PRECISION, flag BOOLEAN, raw BYTEA,"
                + " bits BIT(1), ttz TIME WITH TIME ZONE)");
        jdbcTemplate.execute("COMMENT ON TABLE " + SOURCE_SCHEMA + ".type_src IS '类型转换来源表'");
        for (String column : List.of("id", "name", "body", "payload", "trace", "ip", "d", "t",
                "ts", "tstz", "amount", "ratio", "flag", "raw", "bits", "ttz")) {
            jdbcTemplate.execute("COMMENT ON COLUMN " + SOURCE_SCHEMA + ".type_src." + column
                    + " IS '" + column + " column'");
        }
        jdbcTemplate.update("INSERT INTO " + SOURCE_SCHEMA + ".type_src (id, name, body, payload, trace,"
                        + " ip, d, t, ts, tstz, amount, ratio, flag, raw, bits, ttz)"
                        + " VALUES (1, '类型', 'text-中文', CAST(? AS JSONB), ?, CAST(? AS INET),"
                        + " DATE '2026-12-31', TIME '13:14:15', TIMESTAMP '2026-12-31 13:14:15.123456',"
                        + " TIMESTAMPTZ '2026-12-31 13:14:15.123456+08', 1234.56, 3.25, TRUE,"
                        + " decode('00ff10', 'hex'), B'1', CAST('13:14:15+08' AS TIME WITH TIME ZONE))",
                "{\"a\": 1, \"b\": \"中文\"}", TRACE, "192.168.1.10");
        // Null row: every nullable column must stay NULL (explicit typed getters
        // must not turn missing values into 0/false/empty).
        jdbcTemplate.update("INSERT INTO " + SOURCE_SCHEMA + ".type_src (id) VALUES (2)");
        CollectionTestSupport.syncSource(restTemplate, adminToken, sourceId, SOURCE_SCHEMA);
        UUID assetId = jdbcTemplate.queryForObject(
                "SELECT id FROM gov_asset WHERE source_id = ? AND schema_name = ?"
                        + " AND physical_name = 'type_src' AND asset_type = 'PHYSICAL_TABLE'",
                UUID.class,
                sourceId,
                SOURCE_SCHEMA);
        assertThat(assetId).isNotNull();

        UUID collectionId = createCollection(assetId, "type_copy");
        Map<String, Object> run = runAndAwait(collectionId);
        assertThat(run)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("rowsRead", 2)
                .containsEntry("rowsWritten", 2);
        assertThat(run.get("errorMessage")).isNull();

        // Verify the PostgreSQL target values through typed JDBC getters.
        jdbcTemplate.query("SELECT id, name, body, payload, trace, ip, d, t, ts, tstz, amount,"
                        + " ratio, flag, raw, bits, ttz FROM " + TARGET_SCHEMA + ".type_copy WHERE id = 1",
                rs -> {
                    assertThat(rs.getLong("id")).isEqualTo(1L);
                    assertThat(rs.getString("name")).isEqualTo("类型");
                    assertThat(rs.getString("body")).isEqualTo("text-中文");
                    assertThat(rs.getString("payload")).contains("\"b\"").contains("中文");
                    assertThat(rs.getObject("trace", UUID.class)).isEqualTo(TRACE);
                    assertThat(rs.getString("ip")).isEqualTo("192.168.1.10");
                    assertThat(rs.getObject("d", LocalDate.class)).isEqualTo(LocalDate.of(2026, 12, 31));
                    assertThat(rs.getObject("t", LocalTime.class)).isEqualTo(LocalTime.of(13, 14, 15));
                    assertThat(rs.getObject("ts", LocalDateTime.class))
                            .isEqualTo(LocalDateTime.of(2026, 12, 31, 13, 14, 15, 123456000));
                    assertThat(rs.getObject("tstz", OffsetDateTime.class).toInstant())
                            .isEqualTo(OffsetDateTime.parse("2026-12-31T13:14:15.123456+08:00").toInstant());
                    assertThat(rs.getBigDecimal("amount")).isEqualByComparingTo(new BigDecimal("1234.56"));
                    assertThat(rs.getDouble("ratio")).isEqualTo(3.25d);
                    assertThat(rs.getBoolean("flag")).isTrue();
                    assertThat(rs.getBytes("raw"))
                            .containsExactly((byte) 0x00, (byte) 0xff, (byte) 0x10);
                    // BIT(1) maps to BOOLEAN on PostgreSQL targets.
                    assertThat(rs.getBoolean("bits")).isTrue();
                    assertThat(rs.getObject("ttz", OffsetTime.class))
                            .isEqualTo(OffsetTime.parse("13:14:15+08:00"));
                });

        // The null row keeps every nullable column NULL.
        jdbcTemplate.query("SELECT name, body, payload, trace, ip, d, t, ts, tstz, amount, ratio,"
                        + " flag, raw, bits, ttz FROM " + TARGET_SCHEMA + ".type_copy WHERE id = 2",
                rs -> {
                    for (String column : List.of("name", "body", "payload", "trace", "ip", "d", "t",
                            "ts", "tstz", "amount", "ratio", "flag", "raw", "bits", "ttz")) {
                        assertThat(rs.getObject(column)).as("column %s", column).isNull();
                    }
                });
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private UUID createCollection(UUID sourceAssetId, String targetTable) {
        ResponseEntity<Map<String, Object>> created = post(
                restTemplate,
                "/api/v1/governance/collections",
                collectionBody(
                        unique("type-col"), "类型转换采集", null, sourceAssetId, targetSourceId,
                        TARGET_SCHEMA, targetTable, "FULL_OVERWRITE", true, true),
                adminToken);
        assertThat(created.getStatusCode()).as("create collection: %s", created.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) created.getBody().get("id"));
        createdCollections.add(id);
        return id;
    }

    private Map<String, Object> runAndAwait(UUID collectionId) {
        ResponseEntity<Map<String, Object>> triggered = post(
                restTemplate,
                "/api/v1/governance/collections/" + collectionId + "/run",
                Map.of(),
                adminToken);
        assertThat(triggered.getStatusCode()).as("run trigger: %s", triggered.getBody())
                .isEqualTo(HttpStatus.CREATED);
        UUID runId = UUID.fromString((String) triggered.getBody().get("runId"));
        return CollectionTestSupport.awaitCollectionRun(restTemplate, adminToken, collectionId, runId);
    }
}
