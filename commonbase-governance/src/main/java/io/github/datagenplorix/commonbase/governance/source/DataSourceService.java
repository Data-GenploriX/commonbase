package io.github.datagenplorix.commonbase.governance.source;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.governance.catalog.GovAssetRepository;
import io.github.datagenplorix.commonbase.governance.connector.ConnectionTestResult;
import io.github.datagenplorix.commonbase.governance.connector.ConnectorConfig;
import io.github.datagenplorix.commonbase.governance.connector.MetadataConnector;
import io.github.datagenplorix.commonbase.governance.connector.MetadataConnectorException;
import io.github.datagenplorix.commonbase.governance.connector.MetadataConnectorRegistry;
import io.github.datagenplorix.commonbase.system.audit.AuditContext;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Data source management for Phase 4A. Passwords are encrypted with AES-GCM
 * before persistence and are never returned by the API, audit or logs.
 */
@Service
public class DataSourceService {

    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");
    private static final int MAX_PASSWORD_LENGTH = 1024;
    private static final int MAX_ACTOR_LENGTH = 64;

    private final GovDataSourceRepository repository;
    private final GovAssetRepository assetRepository;
    private final MetadataConnectorRegistry connectorRegistry;
    private final PasswordCipher passwordCipher;
    private final AuditService auditService;

    public DataSourceService(
            GovDataSourceRepository repository,
            GovAssetRepository assetRepository,
            MetadataConnectorRegistry connectorRegistry,
            PasswordCipher passwordCipher,
            AuditService auditService) {
        this.repository = repository;
        this.assetRepository = assetRepository;
        this.connectorRegistry = connectorRegistry;
        this.passwordCipher = passwordCipher;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public PageResult<DataSourceView> list(
            String keyword, String sourceType, Boolean enabled, int page, int size) {
        PageResult.requireValidPage(page, size);
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        String normalizedType = sourceType == null || sourceType.isBlank()
                ? null
                : MetadataConnectorRegistry.normalize(sourceType);
        if (normalizedType != null && !connectorRegistry.supports(normalizedType)) {
            throw new BadRequestException("unsupported sourceType: " + sourceType);
        }
        Specification<GovDataSource> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (!trimmedKeyword.isEmpty()) {
                String pattern = "%" + escapeLike(trimmedKeyword.toLowerCase(Locale.ROOT)) + "%";
                predicates.add(builder.or(
                        builder.like(builder.lower(root.get("code")), pattern, '\\'),
                        builder.like(builder.lower(root.get("name")), pattern, '\\'),
                        builder.like(builder.lower(root.get("description")), pattern, '\\')));
            }
            if (normalizedType != null) {
                predicates.add(builder.equal(root.get("sourceType"), normalizedType));
            }
            if (enabled != null) {
                predicates.add(builder.equal(root.get("enabled"), enabled));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<GovDataSource> result = repository.findAll(
                specification, PageRequest.of(page - 1, size, Sort.by(Sort.Order.asc("id"))));
        List<DataSourceView> items = result.getContent().stream().map(this::toView).toList();
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    @Transactional(readOnly = true)
    public DataSourceView get(long id) {
        return toView(find(id));
    }

    @Transactional
    public DataSourceView create(CreateDataSourceRequest request, AuditContext context) {
        String code = requireText(request.code(), "code", 128);
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw new BadRequestException(
                    "code must start with a letter or digit and contain only letters, digits, '.', '_' or '-'");
        }
        String name = requireText(request.name(), "name", 128);
        String sourceType = MetadataConnectorRegistry.normalize(request.sourceType());
        connectorRegistry.require(sourceType);
        String jdbcUrl = requireText(request.jdbcUrl(), "jdbcUrl", 1024);
        connectorRegistry.validateJdbcUrl(sourceType, jdbcUrl);
        String username = requireText(request.username(), "username", 255);
        String password = request.password();
        if (password == null || password.isBlank()) {
            throw new BadRequestException("password must not be blank");
        }
        if (password.length() > MAX_PASSWORD_LENGTH) {
            throw new BadRequestException("password must be at most " + MAX_PASSWORD_LENGTH + " characters");
        }
        String description = optionalText(request.description(), "description", 512);
        boolean enabled = request.enabled() == null || request.enabled();
        if (repository.existsByCode(code)) {
            throw new ConflictException("data source code already exists: " + code);
        }
        GovDataSource source = new GovDataSource(
                code, name, sourceType, jdbcUrl, username, passwordCipher.encrypt(password));
        source.setDescription(description);
        source.setEnabled(enabled);
        source.setCreatedBy(actor(context));
        source.setUpdatedBy(actor(context));
        GovDataSource saved = repository.saveAndFlush(source);
        auditService.record(context.success(
                "GOV_DATA_SOURCE_CREATE",
                "data_source",
                String.valueOf(saved.getId()),
                "code=" + saved.getCode() + "; sourceType=" + saved.getSourceType()));
        return toView(saved);
    }

    @Transactional
    public DataSourceView update(long id, UpdateDataSourceRequest request, AuditContext context) {
        GovDataSource source = find(id);
        String name = requireText(request.name(), "name", 128);
        String jdbcUrl = requireText(request.jdbcUrl(), "jdbcUrl", 1024);
        connectorRegistry.validateJdbcUrl(source.getSourceType(), jdbcUrl);
        String username = requireText(request.username(), "username", 255);
        String description = optionalText(request.description(), "description", 512);
        if (request.password() != null && request.password().length() > MAX_PASSWORD_LENGTH) {
            throw new BadRequestException("password must be at most " + MAX_PASSWORD_LENGTH + " characters");
        }
        boolean passwordChanged = false;
        if (request.password() != null && !request.password().isBlank()) {
            source.setPasswordCipher(passwordCipher.encrypt(request.password()));
            passwordChanged = true;
        }
        source.setName(name);
        source.setJdbcUrl(jdbcUrl);
        source.setUsername(username);
        source.setDescription(description);
        if (request.enabled() != null) {
            source.setEnabled(request.enabled());
        }
        source.setUpdatedBy(actor(context));
        GovDataSource saved = repository.saveAndFlush(source);
        auditService.record(context.success(
                "GOV_DATA_SOURCE_UPDATE",
                "data_source",
                String.valueOf(saved.getId()),
                "code=" + saved.getCode() + "; enabled=" + saved.isEnabled()
                        + "; passwordChanged=" + passwordChanged));
        return toView(saved);
    }

    @Transactional
    public void delete(long id, AuditContext context) {
        GovDataSource source = find(id);
        if (assetRepository.existsBySourceId(id) || assetRepository.existsByTargetSourceId(id)) {
            throw new ConflictException("data source is referenced by assets and cannot be deleted: " + id);
        }
        String code = source.getCode();
        repository.delete(source);
        repository.flush();
        auditService.record(context.success(
                "GOV_DATA_SOURCE_DELETE", "data_source", String.valueOf(id), "code=" + code));
    }

    /**
     * Always returns a result (HTTP 200); failures are reported in
     * {@code success=false} with a sanitized message.
     */
    public ConnectionTestResult testConnection(long id, AuditContext context) {
        GovDataSource source = find(id);
        ConnectionTestResult result;
        try {
            MetadataConnector connector = connectorRegistry.require(source.getSourceType());
            result = connector.testConnection(connectorConfig(source));
        } catch (RuntimeException exception) {
            result = new ConnectionTestResult(false, "connection failed: " + safeMessage(exception), 0L);
        }
        AuditResult auditResult = result.success() ? AuditResult.SUCCESS : AuditResult.FAILED;
        auditService.record(new AuditEvent(
                context.actor(),
                "GOV_DATA_SOURCE_TEST",
                "data_source",
                String.valueOf(id),
                auditResult,
                context.requestId(),
                context.ip(),
                "code=" + source.getCode() + "; success=" + result.success() + "; latencyMs=" + result.latencyMs()));
        return result;
    }

    public List<String> listSchemas(long id) {
        GovDataSource source = find(id);
        MetadataConnector connector = connectorRegistry.require(source.getSourceType());
        try {
            return connector.listSchemas(connectorConfig(source));
        } catch (IllegalStateException exception) {
            throw new MetadataConnectorException("stored password could not be decrypted", exception);
        }
    }

    public SourceTypeListResponse sourceTypes() {
        return new SourceTypeListResponse(connectorRegistry.sourceTypes());
    }

    public ConnectorConfig connectorConfig(GovDataSource source) {
        String password;
        try {
            password = passwordCipher.decrypt(source.getPasswordCipher());
        } catch (IllegalStateException exception) {
            throw new MetadataConnectorException("stored password could not be decrypted", exception);
        }
        return new ConnectorConfig(source.getJdbcUrl(), source.getUsername(), password);
    }

    public GovDataSource find(long id) {
        return repository.findById(id)
                .orElseThrow(() -> new NotFoundException("data source not found: " + id));
    }

    private static String safeMessage(Throwable throwable) {
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) {
            message = throwable.getClass().getSimpleName();
        }
        message = message.replaceAll("[\\p{Cntrl}]+", " ").trim();
        return message.length() <= 300 ? message : message.substring(0, 300);
    }

    private DataSourceView toView(GovDataSource source) {
        return new DataSourceView(
                source.getId(),
                source.getCode(),
                source.getName(),
                source.getSourceType(),
                source.getJdbcUrl(),
                source.getUsername(),
                source.getPasswordCipher() != null && !source.getPasswordCipher().isBlank(),
                source.getDescription(),
                source.isEnabled(),
                source.getLastSyncAt(),
                source.getLastSyncStatus(),
                source.getLastSyncMessage(),
                source.getCreatedAt(),
                source.getUpdatedAt());
    }

    private static String actor(AuditContext context) {
        String actor = context == null || context.actor() == null ? "system" : context.actor();
        return actor.length() <= MAX_ACTOR_LENGTH ? actor : actor.substring(0, MAX_ACTOR_LENGTH);
    }

    private static String requireText(String raw, String field, int maxLength) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new BadRequestException(field + " must not be blank");
        }
        if (value.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return value;
    }

    private static String optionalText(String raw, String field, int maxLength) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > maxLength) {
            throw new BadRequestException(field + " must be at most " + maxLength + " characters");
        }
        return value;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
