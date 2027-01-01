package io.github.datagenplorix.commonbase.governance.source;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Default {@link DataSourceConnectionResolver}: reads the governance data
 * source and decrypts its password through {@link PasswordCipher}. Internal
 * only; nothing here is exposed through a REST endpoint and the plaintext
 * password is never logged.
 */
@Service
public class GovernanceDataSourceConnectionResolver implements DataSourceConnectionResolver {

    private final GovDataSourceRepository repository;
    private final PasswordCipher passwordCipher;

    public GovernanceDataSourceConnectionResolver(
            GovDataSourceRepository repository, PasswordCipher passwordCipher) {
        this.repository = repository;
        this.passwordCipher = passwordCipher;
    }

    @Override
    @Transactional(readOnly = true)
    public DataSourceConnection resolve(long dataSourceId) {
        GovDataSource source = repository.findById(dataSourceId)
                .orElseThrow(() -> new NotFoundException("data source not found: " + dataSourceId));
        if (!source.isEnabled()) {
            throw new DataSourceUnavailableException("data source is disabled: " + dataSourceId);
        }
        String password;
        try {
            password = passwordCipher.decrypt(source.getPasswordCipher());
        } catch (IllegalStateException exception) {
            throw new DataSourceUnavailableException(
                    "stored password of data source " + dataSourceId + " could not be decrypted", exception);
        }
        return new DataSourceConnection(
                source.getId(),
                source.getCode(),
                source.getSourceType(),
                source.getJdbcUrl(),
                source.getUsername(),
                password);
    }
}
