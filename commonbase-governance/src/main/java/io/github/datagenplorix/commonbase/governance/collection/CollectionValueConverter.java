package io.github.datagenplorix.commonbase.governance.collection;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;

/**
 * Explicit per-column runtime conversion for data collections.
 *
 * <p>The collection SQL mapper ({@link CollectionSqlSupport#mapType}) defines
 * which target column type receives a canonical source type. This class closes
 * the runtime half of that contract: values are read with a type-aware JDBC
 * getter and bound with a type-aware setter for the target dialect instead of
 * passing driver-specific objects ({@code PGobject}, {@code InetAddress},
 * {@code UUID}, {@code byte[]} BIT values, MySQL {@code LocalDateTime}) straight
 * to the other driver. Unsupported source/target combinations fail closed
 * before any target row is written.</p>
 *
 * <p>Notable rules:</p>
 * <ul>
 *   <li>TEXT/VARCHAR/CHAR/LONGTEXT: string values; the M10c mapping already
 *       widened canonical TEXT to MySQL LONGTEXT.</li>
 *   <li>JSON/JSONB: JSON text; PostgreSQL targets receive it through
 *       {@code setObject(..., Types.OTHER)}, MySQL through {@code setString}.</li>
 *   <li>UUID: native {@code UUID} binding for PostgreSQL targets and canonical
 *       string binding for MySQL {@code VARCHAR(36)}.</li>
 *   <li>INET/CIDR, XML and INTERVAL keep text on MySQL targets and use
 *       {@code Types.OTHER} on PostgreSQL targets.</li>
 *   <li>BIT(n): one bit maps to BOOLEAN on PostgreSQL; wider bit fields keep
 *       their width for MySQL targets and are converted through
 *       {@link BigInteger} (MySQL driver reads BIT as {@code byte[]}, PostgreSQL
 *       as a bit string). Wider BIT for PostgreSQL targets is rejected by
 *       {@link CollectionSqlSupport#mapType}.</li>
 *   <li>TIMESTAMP (without time zone)/DATETIME use {@link LocalDateTime};
 *       TIMESTAMPTZ/TIMETZ are only mapped to PostgreSQL targets (MySQL mapping
 *       is rejected by mapType) and use {@link OffsetDateTime}/text.</li>
 *   <li>DATE/TIME use {@link LocalDate}/{@link LocalTime}.</li>
 *   <li>Binary types use {@code byte[]} on both sides.</li>
 *   <li>Numeric/DECIMAL use {@link BigDecimal}; integer types use {@code long};
 *       floating types use {@code double}; BOOLEAN uses {@code boolean}.</li>
 * </ul>
 */
final class CollectionValueConverter {

    private static final Set<String> TEXT_SOURCES = Set.of(
            "TEXT", "TINYTEXT", "MEDIUMTEXT", "LONGTEXT", "VARCHAR", "CHAR", "CHARACTER",
            "CHARACTER VARYING", "BPCHAR", "ENUM", "SET");
    private static final Set<String> TEXT_TARGETS = Set.of(
            "TEXT", "TINYTEXT", "MEDIUMTEXT", "LONGTEXT", "VARCHAR", "CHAR", "CHARACTER",
            "CHARACTER VARYING", "BPCHAR");
    private static final Set<String> BOOLEAN_SOURCES = Set.of("BOOLEAN", "BOOL");
    private static final Set<String> BOOLEAN_TARGETS = Set.of("BOOLEAN", "TINYINT");
    private static final Set<String> INTEGER_SOURCES = Set.of(
            "TINYINT", "SMALLINT", "MEDIUMINT", "INT", "INTEGER", "BIGINT", "YEAR",
            "SERIAL", "SMALLSERIAL", "BIGSERIAL", "INT2", "INT4", "INT8");
    private static final Set<String> INTEGER_TARGETS = Set.of(
            "TINYINT", "SMALLINT", "MEDIUMINT", "INT", "INTEGER", "BIGINT", "YEAR",
            "SMALLSERIAL", "BIGSERIAL");
    private static final Set<String> FLOATING_SOURCES = Set.of(
            "FLOAT", "REAL", "DOUBLE", "DOUBLE PRECISION", "FLOAT4", "FLOAT8");
    private static final Set<String> FLOATING_TARGETS = Set.of(
            "FLOAT", "REAL", "DOUBLE", "DOUBLE PRECISION");
    private static final Set<String> DECIMAL_SOURCES = Set.of("DECIMAL", "NUMERIC");
    private static final Set<String> DECIMAL_TARGETS = Set.of("DECIMAL", "NUMERIC");
    private static final Set<String> BYTES_SOURCES = Set.of(
            "BYTEA", "TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB", "BINARY", "VARBINARY");
    private static final Set<String> BYTES_TARGETS = Set.of(
            "BYTEA", "TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB", "BINARY", "VARBINARY");
    private static final Set<String> LOCAL_DATETIME_SOURCES = Set.of(
            "DATETIME", "TIMESTAMP", "TIMESTAMP WITHOUT TIME ZONE");
    private static final Set<String> LOCAL_DATETIME_TARGETS = Set.of("TIMESTAMP", "DATETIME");
    private static final Set<String> OFFSET_DATETIME_SOURCES = Set.of(
            "TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE");
    private static final Set<String> OFFSET_DATETIME_TARGETS = Set.of(
            "TIMESTAMP WITH TIME ZONE", "TIMESTAMPTZ");
    private static final Set<String> TIME_SOURCES = Set.of("TIME", "TIME WITHOUT TIME ZONE");
    private static final Set<String> TIMETZ_SOURCES = Set.of("TIMETZ", "TIME WITH TIME ZONE");

    private CollectionValueConverter() {
    }

    enum Kind {
        TEXT,
        INTEGER,
        DECIMAL,
        FLOATING,
        BOOLEAN,
        BIT,
        BYTES,
        DATE,
        TIME,
        TIMETZ,
        LOCAL_DATETIME,
        OFFSET_DATETIME,
        UUID,
        JSON,
        PG_OTHER
    }

    /**
     * One source → target column conversion plan.
     *
     * @param kind            runtime conversion family
     * @param sourceMySql     whether the source connection is MySQL (BIT reading differs)
     * @param targetMySql     whether the target connection is MySQL (JSON/BIT/text binding)
     * @param sourceCanonical canonical source type (diagnostics only)
     * @param targetCanonical canonical mapped target type (used for BIT width)
     */
    record Conversion(
            Kind kind,
            boolean sourceMySql,
            boolean targetMySql,
            String sourceCanonical,
            String targetCanonical) {

        void copy(ResultSet source, int sourceIndex, PreparedStatement target, int targetIndex)
                throws SQLException {
            switch (kind) {
                case TEXT -> {
                    String value = source.getString(sourceIndex);
                    if (value == null) {
                        target.setNull(targetIndex, Types.VARCHAR);
                    } else {
                        target.setString(targetIndex, value);
                    }
                }
                case INTEGER -> {
                    long value = source.getLong(sourceIndex);
                    if (source.wasNull()) {
                        target.setNull(targetIndex, Types.BIGINT);
                    } else {
                        target.setLong(targetIndex, value);
                    }
                }
                case DECIMAL -> {
                    BigDecimal value = source.getBigDecimal(sourceIndex);
                    if (value == null) {
                        target.setNull(targetIndex, Types.DECIMAL);
                    } else {
                        target.setBigDecimal(targetIndex, value);
                    }
                }
                case FLOATING -> {
                    double value = source.getDouble(sourceIndex);
                    if (source.wasNull()) {
                        target.setNull(targetIndex, Types.DOUBLE);
                    } else {
                        target.setDouble(targetIndex, value);
                    }
                }
                case BOOLEAN -> {
                    boolean value = source.getBoolean(sourceIndex);
                    if (source.wasNull()) {
                        target.setNull(targetIndex, Types.BOOLEAN);
                    } else {
                        target.setBoolean(targetIndex, value);
                    }
                }
                case BIT -> copyBit(source, sourceIndex, target, targetIndex);
                case BYTES -> {
                    byte[] value = source.getBytes(sourceIndex);
                    if (value == null) {
                        target.setNull(targetIndex, Types.VARBINARY);
                    } else {
                        target.setBytes(targetIndex, value);
                    }
                }
                case DATE -> {
                    LocalDate value = source.getObject(sourceIndex, LocalDate.class);
                    if (value == null) {
                        target.setNull(targetIndex, Types.DATE);
                    } else {
                        target.setObject(targetIndex, value);
                    }
                }
                case TIME -> {
                    LocalTime value = source.getObject(sourceIndex, LocalTime.class);
                    if (value == null) {
                        target.setNull(targetIndex, Types.TIME);
                    } else {
                        target.setObject(targetIndex, value);
                    }
                }
                case TIMETZ -> {
                    // PostgreSQL time with time zone; mapType only allows PostgreSQL
                    // targets. Text with explicit offset avoids driver-specific objects.
                    String value = source.getString(sourceIndex);
                    if (value == null) {
                        target.setNull(targetIndex, Types.OTHER);
                    } else {
                        target.setObject(targetIndex, value, Types.OTHER);
                    }
                }
                case LOCAL_DATETIME -> {
                    LocalDateTime value = source.getObject(sourceIndex, LocalDateTime.class);
                    if (value == null) {
                        target.setNull(targetIndex, Types.TIMESTAMP);
                    } else {
                        target.setObject(targetIndex, value);
                    }
                }
                case OFFSET_DATETIME -> {
                    OffsetDateTime value = source.getObject(sourceIndex, OffsetDateTime.class);
                    if (value == null) {
                        target.setNull(targetIndex, Types.TIMESTAMP_WITH_TIMEZONE);
                    } else {
                        target.setObject(targetIndex, value);
                    }
                }
                case UUID -> {
                    UUID value = source.getObject(sourceIndex, UUID.class);
                    if (value == null) {
                        target.setNull(targetIndex, targetMySql ? Types.VARCHAR : Types.OTHER);
                    } else if (targetMySql) {
                        target.setString(targetIndex, value.toString());
                    } else {
                        target.setObject(targetIndex, value);
                    }
                }
                case JSON -> {
                    String value = source.getString(sourceIndex);
                    if (value == null) {
                        target.setNull(targetIndex, targetMySql ? Types.VARCHAR : Types.OTHER);
                    } else if (targetMySql) {
                        target.setString(targetIndex, value);
                    } else {
                        target.setObject(targetIndex, value, Types.OTHER);
                    }
                }
                case PG_OTHER -> {
                    // PostgreSQL inet/cidr/xml/interval text with Types.OTHER; MySQL
                    // targets use the TEXT kind (setString).
                    String value = source.getString(sourceIndex);
                    if (value == null) {
                        target.setNull(targetIndex, Types.OTHER);
                    } else {
                        target.setObject(targetIndex, value, Types.OTHER);
                    }
                }
                default -> throw new SQLException("unsupported collection conversion kind: " + kind);
            }
        }

        private void copyBit(
                ResultSet source, int sourceIndex, PreparedStatement target, int targetIndex)
                throws SQLException {
            String targetBase = CollectionSqlSupport.baseOf(targetCanonical);
            if ("BOOLEAN".equals(targetBase)) {
                boolean value;
                if (sourceMySql) {
                    value = source.getBoolean(sourceIndex);
                    if (source.wasNull()) {
                        target.setNull(targetIndex, Types.BOOLEAN);
                        return;
                    }
                } else {
                    // PostgreSQL BIT(1) is read as a bit string ("0"/"1"); using the
                    // boolean getter is driver-dependent and not part of the JDBC
                    // contract for bit types.
                    String bits = source.getString(sourceIndex);
                    if (bits == null) {
                        target.setNull(targetIndex, Types.BOOLEAN);
                        return;
                    }
                    value = "1".equals(bits.trim());
                }
                target.setBoolean(targetIndex, value);
                return;
            }
            // MySQL BIT(n) target: normalize the source representation to a bit
            // value. MySQL returns byte[] (big-endian, unsigned), PostgreSQL a
            // "1010" bit string.
            BigInteger bits;
            if (sourceMySql) {
                byte[] raw = source.getBytes(sourceIndex);
                if (raw == null) {
                    target.setNull(targetIndex, Types.BIT);
                    return;
                }
                bits = raw.length == 0 ? BigInteger.ZERO : new BigInteger(1, raw);
            } else {
                String text = source.getString(sourceIndex);
                if (text == null) {
                    target.setNull(targetIndex, Types.BIT);
                    return;
                }
                String trimmed = text.trim();
                bits = trimmed.isEmpty() ? BigInteger.ZERO : new BigInteger(trimmed, 2);
            }
            int width = bitWidth(targetCanonical);
            if (width <= 1) {
                target.setBoolean(targetIndex, bits.signum() != 0);
            } else {
                // Connector/J accepts BigInteger for BIT(n); the probe against real
                // MySQL 8.4 confirmed a round-trip through BIT(8).
                target.setObject(targetIndex, bits);
            }
        }
    }

    /**
     * Builds the runtime plan for one column.
     *
     * @param sourceDialect      POSTGRESQL or MYSQL
     * @param targetDialect      POSTGRESQL or MYSQL
     * @param sourceCanonical    canonical source type (e.g. {@code JSONB}, {@code BIT(8)})
     * @param targetMappedType   canonical mapped target type from
     *                           {@link CollectionSqlSupport#mapType}
     * @throws IllegalArgumentException when the source/target combination has no
     *         explicit runtime conversion (fail closed)
     */
    static Conversion resolve(
            String sourceDialect,
            String targetDialect,
            String sourceCanonical,
            String targetMappedType) {
        boolean sourceMySql = CollectionSqlSupport.MYSQL.equals(sourceDialect);
        boolean targetMySql = CollectionSqlSupport.MYSQL.equals(targetDialect);
        String sourceBase = CollectionSqlSupport.baseOf(sourceCanonical);
        String targetBase = CollectionSqlSupport.baseOf(targetMappedType);
        Kind kind = classify(sourceBase, targetBase, sourceCanonical, targetMappedType);
        return new Conversion(kind, sourceMySql, targetMySql, sourceCanonical, targetMappedType);
    }

    private static Kind classify(
            String sourceBase, String targetBase, String sourceCanonical, String targetMappedType) {
        if (TEXT_SOURCES.contains(sourceBase)) {
            requireTarget(TEXT_TARGETS, targetBase, sourceCanonical, targetMappedType);
            return Kind.TEXT;
        }
        if (BOOLEAN_SOURCES.contains(sourceBase)) {
            requireTarget(BOOLEAN_TARGETS, targetBase, sourceCanonical, targetMappedType);
            return Kind.BOOLEAN;
        }
        if (INTEGER_SOURCES.contains(sourceBase)) {
            requireTarget(INTEGER_TARGETS, targetBase, sourceCanonical, targetMappedType);
            return Kind.INTEGER;
        }
        if (FLOATING_SOURCES.contains(sourceBase)) {
            requireTarget(FLOATING_TARGETS, targetBase, sourceCanonical, targetMappedType);
            return Kind.FLOATING;
        }
        if (DECIMAL_SOURCES.contains(sourceBase)) {
            requireTarget(DECIMAL_TARGETS, targetBase, sourceCanonical, targetMappedType);
            return Kind.DECIMAL;
        }
        if ("BIT".equals(sourceBase)) {
            if (!"BOOLEAN".equals(targetBase) && !"BIT".equals(targetBase)) {
                throw unsupported(sourceCanonical, targetMappedType);
            }
            int sourceWidth = bitWidth(sourceCanonical);
            if ("BOOLEAN".equals(targetBase) && sourceWidth > 1) {
                // A wider bit field cannot become a boolean without losing bits.
                throw unsupported(sourceCanonical, targetMappedType);
            }
            if ("BIT".equals(targetBase) && bitWidth(targetMappedType) < sourceWidth) {
                throw unsupported(sourceCanonical, targetMappedType);
            }
            return Kind.BIT;
        }
        if (BYTES_SOURCES.contains(sourceBase)) {
            requireTarget(BYTES_TARGETS, targetBase, sourceCanonical, targetMappedType);
            return Kind.BYTES;
        }
        if ("DATE".equals(sourceBase)) {
            if (!"DATE".equals(targetBase)) {
                throw unsupported(sourceCanonical, targetMappedType);
            }
            return Kind.DATE;
        }
        if (TIME_SOURCES.contains(sourceBase)) {
            if (!"TIME".equals(targetBase)) {
                throw unsupported(sourceCanonical, targetMappedType);
            }
            return Kind.TIME;
        }
        if (TIMETZ_SOURCES.contains(sourceBase)) {
            if (!"TIME WITH TIME ZONE".equals(targetBase)) {
                throw unsupported(sourceCanonical, targetMappedType);
            }
            return Kind.TIMETZ;
        }
        if (LOCAL_DATETIME_SOURCES.contains(sourceBase)) {
            requireTarget(LOCAL_DATETIME_TARGETS, targetBase, sourceCanonical, targetMappedType);
            return Kind.LOCAL_DATETIME;
        }
        if (OFFSET_DATETIME_SOURCES.contains(sourceBase)) {
            requireTarget(OFFSET_DATETIME_TARGETS, targetBase, sourceCanonical, targetMappedType);
            return Kind.OFFSET_DATETIME;
        }
        if ("UUID".equals(sourceBase)) {
            if ("UUID".equals(targetBase)) {
                return Kind.UUID;
            }
            if (TEXT_TARGETS.contains(targetBase)) {
                // MySQL has no UUID type; mapType maps it to VARCHAR(36) and the
                // canonical UUID text is bound with setString.
                return Kind.TEXT;
            }
            throw unsupported(sourceCanonical, targetMappedType);
        }
        if ("JSON".equals(sourceBase) || "JSONB".equals(sourceBase)) {
            if ("JSON".equals(targetBase) || "JSONB".equals(targetBase)) {
                return Kind.JSON;
            }
            throw unsupported(sourceCanonical, targetMappedType);
        }
        if ("INET".equals(sourceBase) || "CIDR".equals(sourceBase)) {
            if ("INET".equals(targetBase) || "CIDR".equals(targetBase)) {
                return Kind.PG_OTHER;
            }
            if (TEXT_TARGETS.contains(targetBase)) {
                return Kind.TEXT;
            }
            throw unsupported(sourceCanonical, targetMappedType);
        }
        if ("XML".equals(sourceBase) || "INTERVAL".equals(sourceBase)) {
            if (sourceBase.equals(targetBase)) {
                return Kind.PG_OTHER;
            }
            if (TEXT_TARGETS.contains(targetBase)) {
                return Kind.TEXT;
            }
            throw unsupported(sourceCanonical, targetMappedType);
        }
        throw unsupported(sourceCanonical, targetMappedType);
    }

    private static void requireTarget(
            Set<String> allowedTargets,
            String targetBase,
            String sourceCanonical,
            String targetMappedType) {
        if (!allowedTargets.contains(targetBase)) {
            throw unsupported(sourceCanonical, targetMappedType);
        }
    }

    private static IllegalArgumentException unsupported(
            String sourceCanonical, String targetMappedType) {
        return new IllegalArgumentException(
                "unsupported runtime conversion from source type " + sourceCanonical
                        + " to target type " + targetMappedType
                        + "; cast the source column to a supported type or use a dedicated view");
    }

    private static int bitWidth(String targetCanonical) {
        String args = CollectionSqlSupport.argsOf(targetCanonical);
        if (args.isEmpty()) {
            return 1;
        }
        try {
            return Integer.parseInt(args.trim());
        } catch (NumberFormatException exception) {
            return 1;
        }
    }
}
