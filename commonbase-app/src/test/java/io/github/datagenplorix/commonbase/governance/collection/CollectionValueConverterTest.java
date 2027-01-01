package io.github.datagenplorix.commonbase.governance.collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Planning coverage for {@link CollectionValueConverter}: every canonical
 * source/target pair that {@link CollectionSqlSupport#mapType} maps must have an
 * explicit runtime conversion, and combinations without a safe conversion must
 * fail closed before any target row is written. Actual driver value round-trips
 * are covered by the PostgreSQL integration tests and by the opt-in real MySQL
 * acceptance ({@code RealMySqlGovernanceIntegrationTest}).
 */
class CollectionValueConverterTest {

    private static final String PG = CollectionSqlSupport.POSTGRESQL;
    private static final String MYSQL = CollectionSqlSupport.MYSQL;

    @Test
    void everyMappedPostgresSourceHasARuntimeConversion() {
        List<String> postgresSources = List.of(
                "TINYINT", "SMALLINT", "INTEGER", "BIGINT", "REAL", "DOUBLE PRECISION",
                "NUMERIC(12,2)", "DECIMAL(10,2)", "BOOLEAN", "CHAR(8)", "VARCHAR(64)", "TEXT",
                "BYTEA", "DATE", "TIME", "TIMESTAMP", "TIMESTAMP WITH TIME ZONE",
                "TIME WITH TIME ZONE", "JSON", "JSONB", "UUID", "BIT(1)", "INET", "CIDR",
                "XML", "INTERVAL");
        for (String source : postgresSources) {
            for (String target : List.of(PG, MYSQL)) {
                String mapped = mapIfSupported(target, source);
                if (mapped == null) {
                    continue;
                }
                CollectionValueConverter.Conversion conversion =
                        CollectionValueConverter.resolve(PG, target, source, mapped);
                assertThat(conversion).as("%s -> %s (%s)", source, target, mapped).isNotNull();
            }
        }
    }

    @Test
    void everyMappedMysqlSourceHasARuntimeConversion() {
        List<String> mysqlSources = List.of(
                "TINYINT", "SMALLINT", "MEDIUMINT", "INT", "BIGINT", "FLOAT", "DOUBLE",
                "DECIMAL(12,2)", "BOOLEAN", "CHAR(8)", "VARCHAR(64)", "TEXT", "TINYTEXT",
                "MEDIUMTEXT", "LONGTEXT", "BINARY(4)", "VARBINARY(8)", "TINYBLOB", "BLOB",
                "MEDIUMBLOB", "LONGBLOB", "DATE", "TIME", "DATETIME", "TIMESTAMP", "JSON",
                "YEAR", "BIT(1)", "BIT(8)", "ENUM", "SET");
        for (String source : mysqlSources) {
            for (String target : List.of(PG, MYSQL)) {
                String mapped = mapIfSupported(target, source);
                if (mapped == null) {
                    continue;
                }
                CollectionValueConverter.Conversion conversion =
                        CollectionValueConverter.resolve(MYSQL, target, source, mapped);
                assertThat(conversion).as("%s -> %s (%s)", source, target, mapped).isNotNull();
            }
        }
    }

    @Test
    void unsupportedRuntimeConversionsFailClosed() {
        // TIMESTAMPTZ -> MySQL DATETIME is rejected by mapType; the converter also
        // refuses it if called directly with a mismatched mapped type.
        assertThatThrownBy(() -> CollectionValueConverter.resolve(
                PG, MYSQL, "TIMESTAMP WITH TIME ZONE", "DATETIME"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported runtime conversion")
                .hasMessageContaining("TIMESTAMP WITH TIME ZONE");
        assertThatThrownBy(() -> CollectionValueConverter.resolve(
                MYSQL, PG, "BIT(8)", "BOOLEAN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BIT(8)");
        assertThatThrownBy(() -> CollectionValueConverter.resolve(
                PG, MYSQL, "GEOMETRY", "TEXT"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported runtime conversion");
        assertThatThrownBy(() -> CollectionValueConverter.resolve(
                PG, MYSQL, "TIME WITH TIME ZONE", "TIME"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TIME WITH TIME ZONE");
    }

    @Test
    void typedFamiliesResolveForRepresentativeCombinations() {
        assertResolves(PG, PG, "INTEGER", "INTEGER");
        assertResolves(PG, MYSQL, "TEXT", "LONGTEXT");
        assertResolves(PG, MYSQL, "JSONB", "JSON");
        assertResolves(PG, MYSQL, "UUID", "VARCHAR(36)");
        assertResolves(PG, MYSQL, "BYTEA", "LONGBLOB");
        assertResolves(PG, MYSQL, "INET", "TEXT");
        assertResolves(PG, MYSQL, "BOOLEAN", "TINYINT(1)");
        assertResolves(PG, MYSQL, "BIT(1)", "BIT(1)");
        assertResolves(PG, PG, "BIT(1)", "BOOLEAN");
        assertResolves(PG, PG, "TIMESTAMP WITH TIME ZONE", "TIMESTAMP WITH TIME ZONE");
        assertResolves(MYSQL, PG, "YEAR", "SMALLINT");
        assertResolves(MYSQL, MySQLTarget.TARGET, "YEAR", "YEAR");
        assertResolves(MYSQL, PG, "TINYINT", "SMALLINT");
        assertResolves(MYSQL, PG, "BIT(1)", "BOOLEAN");
        assertResolves(MYSQL, MYSQL, "BIT(8)", "BIT(8)");
        assertResolves(MYSQL, PG, "LONGTEXT", "TEXT");
        assertResolves(MYSQL, PG, "LONGBLOB", "BYTEA");
        assertResolves(MYSQL, PG, "DATETIME", "TIMESTAMP");
    }

    /** Alias to make the MySQL-target intent explicit in the assertions above. */
    private static final class MySQLTarget {
        private static final String TARGET = MYSQL;
    }

    private static void assertResolves(
            String sourceDialect, String targetDialect, String source, String mappedTarget) {
        assertThat(CollectionValueConverter.resolve(sourceDialect, targetDialect, source, mappedTarget))
                .as("%s %s -> %s %s", sourceDialect, source, targetDialect, mappedTarget)
                .isNotNull();
    }

    private static String mapIfSupported(String targetDialect, String source) {
        try {
            return CollectionSqlSupport.mapType(targetDialect, source);
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
    }
}
