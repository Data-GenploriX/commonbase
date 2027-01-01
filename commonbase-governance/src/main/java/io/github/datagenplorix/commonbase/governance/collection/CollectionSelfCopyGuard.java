package io.github.datagenplorix.commonbase.governance.collection;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Properties;

import org.springframework.stereotype.Service;

import io.github.datagenplorix.commonbase.governance.identifiers.JdbcIdentifierRules;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnection;
import io.github.datagenplorix.commonbase.governance.source.DataSourceConnectionResolver;

/**
 * Rejects collections whose source and target are the same physical relation.
 *
 * <p>Two relations are treated as the same physical source when they are
 * reached through the same data source <em>or</em> through an identically
 * configured data source (same type and JDBC URL). The latter catches two
 * {@code gov_data_source} rows that point at the same database, which is a
 * common way to separate read and write credentials. For the same physical
 * database and the same schema/table, both {@code FULL_OVERWRITE} and
 * {@code APPEND} are refused before anything is written: copying a table onto
 * itself can duplicate rows (APPEND), make {@code FULL_OVERWRITE} read rows a
 * previous statement deleted or filtered, or silently drop rows that the
 * source query does not return.</p>
 *
 * <p>For a same-source {@code PHYSICAL_VIEW} → target table the relation names
 * differ, so the guard additionally checks whether the view depends on the
 * target relation:</p>
 * <ul>
 *   <li>PostgreSQL: the recursive {@code pg_depend}/{@code pg_rewrite}
 *       dependency closure of the view is inspected (direct and transitive
 *       view-on-view references to the target relation are detected from the
 *       catalog, not by parsing SQL text). If the probe cannot be completed the
 *       collection is refused conservatively because self-copy safety cannot
 *       be confirmed. A relation that is not a view/materialized view at all
 *       cannot dynamically read the target, so it falls back to the plain
 *       table self-copy rule above. The walk follows the catalog dependencies
 *       recorded for the view's rewrite rules (tables, views and materialized
 *       views, directly or through other views). A reference hidden inside a
 *       function body — for example a view calling a user-defined function
 *       that reads the target — is not represented in {@code pg_depend} and is
 *       therefore not detected; PostgreSQL itself does not track such
 *       dependencies for view invalidation either.</li>
 *   <li>MySQL: view dependency metadata is not exposed reliably enough (view
 *       definitions are rewritten SQL text and matching identifiers in text
 *       can be fooled by literals/aliases), so every same-source view → table
 *       collection is refused conservatively. Copying a MySQL view to a table
 *       on a different data source remains allowed.</li>
 * </ul>
 *
 * <p>The guard is evaluated when a definition is created/updated and again by
 * the execution service before it deletes or inserts any target row. Note that
 * a view can be replaced ({@code CREATE OR REPLACE VIEW}) after a definition
 * passed validation; the execution-time check catches that case.</p>
 */
@Service
public class CollectionSelfCopyGuard {

    /** Timeout for the read-only dependency probe (login and connect). */
    static final int PROBE_LOGIN_TIMEOUT_SECONDS = 10;
    /** Statement timeout for the read-only dependency probe. */
    static final int PROBE_QUERY_TIMEOUT_SECONDS = 10;

    /**
     * Recursive closure of the relations a view depends on, followed by the
     * checks "does the view exist" and "does the closure contain the target
     * relation". The base row is the source view/materialized view itself; a
     * target that names the view itself matches in the target check and is
     * therefore refused as a self-target too. The rewrite-rule dependency on
     * the view itself is skipped to keep the walk acyclic.
     */
    private static final String POSTGRES_VIEW_DEPENDENCY_SQL =
            "WITH RECURSIVE view_deps(relid) AS ("
                    + " SELECT c.oid FROM pg_class c"
                    + " JOIN pg_namespace n ON n.oid = c.relnamespace"
                    + " WHERE n.nspname = ? AND c.relname = ? AND c.relkind IN ('v', 'm')"
                    + " UNION"
                    + " SELECT d.refobjid FROM pg_depend d"
                    + " JOIN pg_rewrite r ON r.oid = d.objid"
                    + " JOIN view_deps vd ON vd.relid = r.ev_class"
                    + " WHERE d.classid = 'pg_rewrite'::regclass"
                    + " AND d.refclassid = 'pg_class'::regclass"
                    + " AND d.refobjid <> r.ev_class"
                    + ")"
                    + " SELECT (SELECT COUNT(*) FROM view_deps) > 0 AS view_found,"
                    + " EXISTS (SELECT 1 FROM view_deps vd"
                    + " JOIN pg_class tc ON tc.oid = vd.relid"
                    + " JOIN pg_namespace tn ON tn.oid = tc.relnamespace"
                    + " WHERE tn.nspname = ? AND tc.relname = ?"
                    + " AND tc.relkind IN ('r', 'p', 'v', 'm', 'f')) AS references_target";

    private final DataSourceConnectionResolver connectionResolver;

    public CollectionSelfCopyGuard(DataSourceConnectionResolver connectionResolver) {
        this.connectionResolver = connectionResolver;
    }

    /**
     * Checks whether a collection would copy a relation onto itself.
     *
     * @return a human-readable rejection reason, or {@code null} when the
     *         collection is safe
     */
    public String selfCopyViolation(
            CollectionRepository.AssetRef sourceAsset,
            CollectionRepository.DataSourceRef sourceSource,
            CollectionRepository.DataSourceRef targetSource,
            String targetSchemaName,
            String targetTableName) {
        if (sourceAsset == null || sourceSource == null || targetSource == null) {
            return null;
        }
        if (!samePhysicalSource(sourceSource, targetSource)) {
            return null;
        }
        String sourceType = sourceSource.sourceType();
        String sourceSchema = trimToEmpty(sourceAsset.schemaName());
        String sourceRelation = trimToEmpty(sourceAsset.physicalName());
        String targetSchema = trimToEmpty(targetSchemaName);
        String targetTable = trimToEmpty(targetTableName);
        String qualifiedSource = qualified(sourceSchema, sourceRelation);
        String qualifiedTarget = qualified(targetSchema, targetTable);
        if (sameRelation(sourceType, sourceSchema, sourceRelation, targetSchema, targetTable)) {
            return "collection source and target refer to the same relation " + qualifiedSource
                    + "; a collection cannot copy a relation onto itself";
        }
        if (!"PHYSICAL_VIEW".equals(sourceAsset.assetType())) {
            return null;
        }
        if (!CollectionSqlSupport.POSTGRESQL.equals(sourceType)) {
            // MySQL: no reliable view dependency metadata; refuse conservatively
            // instead of parsing rewritten view text.
            return "source view " + qualifiedSource + " and target table " + qualifiedTarget
                    + " belong to the same " + sourceType + " data source; view dependencies cannot be"
                    + " verified reliably, so copying a view onto a table in the same data source is not"
                    + " allowed";
        }
        return postgresViewDependencyViolation(
                sourceSource, qualifiedSource, sourceSchema, sourceRelation, qualifiedTarget,
                targetSchema, targetTable);
    }

    /**
     * @return whether the two data source rows reach the same physical
     *         database: the same row, or an identically configured row (same
     *         source type and identical trimmed JDBC URL)
     */
    static boolean samePhysicalSource(
            CollectionRepository.DataSourceRef source, CollectionRepository.DataSourceRef target) {
        if (source == null || target == null) {
            return false;
        }
        if (source.id() == target.id()) {
            return true;
        }
        if (!Objects.equals(source.sourceType(), target.sourceType())) {
            return false;
        }
        String sourceUrl = trimToEmpty(source.jdbcUrl());
        String targetUrl = trimToEmpty(target.jdbcUrl());
        return !sourceUrl.isEmpty() && sourceUrl.equals(targetUrl);
    }

    /**
     * @return whether source and target name the same schema/table. PostgreSQL
     *         identifiers are compared exactly (quoted identifiers are
     *         case-sensitive); MySQL compares case-insensitively because table
     *         and database name case sensitivity depends on the server's
     *         {@code lower_case_table_names} setting.
     */
    static boolean sameRelation(
            String sourceType,
            String sourceSchema,
            String sourceRelation,
            String targetSchema,
            String targetTable) {
        // Definition-time validation has no target connection, so MySQL table
        // names use the conservative case-insensitive setting; PostgreSQL is
        // always exact.
        int caseMode = JdbcIdentifierRules.isMySql(sourceType)
                ? JdbcIdentifierRules.MYSQL_CASE_INSENSITIVE
                : JdbcIdentifierRules.MYSQL_CASE_SENSITIVE;
        return JdbcIdentifierRules.tableOrSchemaEquals(sourceType, caseMode, sourceRelation, targetTable)
                && JdbcIdentifierRules.tableOrSchemaEquals(sourceType, caseMode, sourceSchema, targetSchema);
    }

    private String postgresViewDependencyViolation(
            CollectionRepository.DataSourceRef sourceSource,
            String qualifiedSource,
            String sourceSchema,
            String sourceRelation,
            String qualifiedTarget,
            String targetSchema,
            String targetTable) {
        DataSourceConnection connectionInfo;
        try {
            connectionInfo = connectionResolver.resolve(sourceSource.id());
        } catch (RuntimeException exception) {
            return unableToVerify(qualifiedSource, qualifiedTarget, "source data source is unavailable");
        }
        Properties properties = CollectionExecutionService.connectionProperties(
                connectionInfo, PROBE_LOGIN_TIMEOUT_SECONDS);
        try (Connection connection = DriverManager.getConnection(connectionInfo.jdbcUrl(), properties)) {
            try {
                connection.setReadOnly(true);
            } catch (SQLException ignored) {
                // read-only is a hint for some drivers; the probe only reads catalogs
            }
            try (PreparedStatement statement =
                    connection.prepareStatement(POSTGRES_VIEW_DEPENDENCY_SQL)) {
                statement.setQueryTimeout(PROBE_QUERY_TIMEOUT_SECONDS);
                statement.setString(1, sourceSchema);
                statement.setString(2, sourceRelation);
                statement.setString(3, targetSchema);
                statement.setString(4, targetTable);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) {
                        return unableToVerify(qualifiedSource, qualifiedTarget, "no dependency result");
                    }
                    boolean viewFound = resultSet.getBoolean(1);
                    boolean referencesTarget = resultSet.getBoolean(2);
                    if (!viewFound) {
                        // The relation at the source name is not a view or
                        // materialized view (for example stale metadata after
                        // the view was replaced by a table). Such a relation
                        // cannot dynamically read the target, and the plain
                        // self-relation check above already covers the case
                        // where it is the target table itself.
                        return null;
                    }
                    if (referencesTarget) {
                        return "source view " + qualifiedSource + " references target table "
                                + qualifiedTarget + " in the same database; copying the view onto that"
                                + " target could delete or duplicate rows and is not allowed";
                    }
                    return null;
                }
            }
        } catch (SQLException exception) {
            return unableToVerify(
                    qualifiedSource, qualifiedTarget, "SQLState " + safeSqlState(exception));
        }
    }

    private static String unableToVerify(String qualifiedSource, String qualifiedTarget, String detail) {
        return "unable to verify whether source view " + qualifiedSource + " references target table "
                + qualifiedTarget + " (" + detail + "); refusing the collection because self-copy safety"
                + " cannot be confirmed";
    }

    private static String safeSqlState(SQLException exception) {
        String state = exception.getSQLState();
        if (state == null) {
            return "unknown";
        }
        String safe = state.replaceAll("[^A-Za-z0-9]", "");
        if (safe.isEmpty()) {
            return "unknown";
        }
        return safe.length() <= 12 ? safe : safe.substring(0, 12);
    }

    private static String qualified(String schema, String relation) {
        if (schema == null || schema.isEmpty()) {
            return relation;
        }
        return schema + "." + relation;
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
