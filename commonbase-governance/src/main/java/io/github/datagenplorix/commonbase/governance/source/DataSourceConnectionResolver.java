package io.github.datagenplorix.commonbase.governance.source;

/**
 * Internal server-side API to resolve a governance data source into a JDBC
 * connection description. It exists so the engine module never reads or
 * decrypts {@code gov_data_source} directly.
 *
 * <p>Implementations must not be exposed through REST and must never log the
 * returned password.</p>
 */
public interface DataSourceConnectionResolver {

    /**
     * Resolves an enabled data source for query execution.
     *
     * @param dataSourceId id of the governance data source
     * @return the connection description with the decrypted password
     * @throws io.github.datagenplorix.commonbase.system.security.NotFoundException
     *         when the data source does not exist
     * @throws DataSourceUnavailableException when the data source is disabled or
     *         its stored password cannot be decrypted
     */
    DataSourceConnection resolve(long dataSourceId);
}
