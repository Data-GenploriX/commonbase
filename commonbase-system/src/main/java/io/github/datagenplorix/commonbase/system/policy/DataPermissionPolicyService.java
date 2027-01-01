package io.github.datagenplorix.commonbase.system.policy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;

/**
 * CRUD service for data permission policies. Create, update and delete are
 * recorded through the shared {@link AuditService} with the current login name
 * as actor.
 */
@Service
public class DataPermissionPolicyService {

    static final int MAX_PAGE_SIZE = 100;

    private static final String AUDIT_RESOURCE_TYPE = "data_policy";
    private static final String AUDIT_ACTION_CREATE = "DATA_POLICY_CREATE";
    private static final String AUDIT_ACTION_UPDATE = "DATA_POLICY_UPDATE";
    private static final String AUDIT_ACTION_DELETE = "DATA_POLICY_DELETE";
    private static final String UNKNOWN_ACTOR = "system";
    private static final List<String> SUBJECT_TYPES = List.of("USER", "ROLE", "ORG_NODE");
    private static final List<String> RESOURCE_TYPES = List.of("DATASET", "TABLE", "COLUMN");
    private static final List<String> ACTIONS = List.of("QUERY", "EXPORT");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final DataPermissionPolicyRepository repository;
    private final AuditService auditService;
    private final DataPolicyReferenceValidator referenceValidator;

    public DataPermissionPolicyService(
            DataPermissionPolicyRepository repository,
            AuditService auditService,
            DataPolicyReferenceValidator referenceValidator) {
        this.repository = repository;
        this.auditService = auditService;
        this.referenceValidator = referenceValidator;
    }

    @Transactional(readOnly = true)
    public PolicyPageResult<DataPolicyView> list(
            int page,
            int size,
            String subjectType,
            String subjectId,
            String resourceType,
            String resourceId) {
        requirePage(page, size);
        String subjectTypeFilter = codeFilter(subjectType);
        String subjectIdFilter = trimToNull(subjectId);
        String resourceTypeFilter = codeFilter(resourceType);
        String resourceIdFilter = trimToNull(resourceId);

        Specification<DataPermissionPolicy> specification = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (subjectTypeFilter != null) {
                predicates.add(cb.equal(root.get("subjectType"), subjectTypeFilter));
            }
            if (subjectIdFilter != null) {
                predicates.add(cb.equal(root.get("subjectId"), subjectIdFilter));
            }
            if (resourceTypeFilter != null) {
                predicates.add(cb.equal(root.get("resourceType"), resourceTypeFilter));
            }
            if (resourceIdFilter != null) {
                predicates.add(cb.equal(root.get("resourceId"), resourceIdFilter));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        Pageable pageable = PageRequest.of(page - 1, size, Sort.by(Sort.Direction.DESC, "id"));
        Page<DataPermissionPolicy> result = repository.findAll(specification, pageable);
        List<DataPolicyView> items = result.getContent().stream().map(DataPolicyView::from).toList();
        return new PolicyPageResult<>(items, result.getTotalElements(), page, size);
    }

    @Transactional
    public DataPolicyView create(DataPolicyRequest request, String clientIp, String requestId) {
        ValidatedPolicy validated = validate(request);
        String actor = currentActor();
        Instant now = Instant.now();
        DataPermissionPolicy policy = new DataPermissionPolicy();
        apply(policy, validated);
        policy.setCreatedBy(actor);
        policy.setCreatedAt(now);
        policy.setUpdatedBy(actor);
        policy.setUpdatedAt(now);
        DataPermissionPolicy saved = repository.save(policy);
        recordAudit(actor, AUDIT_ACTION_CREATE, saved, clientIp, requestId);
        return DataPolicyView.from(saved);
    }

    @Transactional
    public DataPolicyView update(long id, DataPolicyRequest request, String clientIp, String requestId) {
        ValidatedPolicy validated = validate(request);
        DataPermissionPolicy policy = repository.findById(id)
                .orElseThrow(() -> new PolicyNotFoundException(id));
        String actor = currentActor();
        apply(policy, validated);
        policy.setUpdatedBy(actor);
        policy.setUpdatedAt(Instant.now());
        DataPermissionPolicy saved = repository.save(policy);
        recordAudit(actor, AUDIT_ACTION_UPDATE, saved, clientIp, requestId);
        return DataPolicyView.from(saved);
    }

    @Transactional
    public void delete(long id, String clientIp, String requestId) {
        DataPermissionPolicy policy = repository.findById(id)
                .orElseThrow(() -> new PolicyNotFoundException(id));
        String actor = currentActor();
        repository.delete(policy);
        recordAudit(actor, AUDIT_ACTION_DELETE, policy, clientIp, requestId);
    }

    private ValidatedPolicy validate(DataPolicyRequest request) {
        if (request == null) {
            throw new PolicyValidationException("request body is required");
        }
        String subjectType = code(request.subjectType(), "subjectType", 32);
        String subjectId = text(request.subjectId(), "subjectId", 128);
        String resourceType = code(request.resourceType(), "resourceType", 32);
        String resourceId = text(request.resourceId(), "resourceId", 256);
        String action = code(request.action(), "action", 32);
        String effectValue = code(request.effect(), "effect", 16);

        requireOneOf(subjectType, SUBJECT_TYPES, "subjectType");
        requireOneOf(resourceType, RESOURCE_TYPES, "resourceType");
        requireOneOf(action, ACTIONS, "action");

        PolicyEffect effect;
        if ("DENY".equals(effectValue)) {
            effect = PolicyEffect.DENY;
        } else if ("MASK".equals(effectValue)) {
            effect = PolicyEffect.MASK;
        } else {
            throw new PolicyValidationException("effect must be DENY or MASK");
        }

        String maskValue = trimToNull(request.maskType());
        MaskType maskType = null;
        if (effect == PolicyEffect.MASK) {
            if (!"COLUMN".equals(resourceType)) {
                throw new PolicyValidationException(
                        "effect MASK is only allowed when resourceType is COLUMN");
            }
            if (maskValue == null) {
                throw new PolicyValidationException("maskType is required when effect is MASK");
            }
            if ("NULL".equals(maskValue.toUpperCase(Locale.ROOT))) {
                maskType = MaskType.NULL;
            } else if ("PARTIAL".equals(maskValue.toUpperCase(Locale.ROOT))) {
                maskType = MaskType.PARTIAL;
            } else {
                throw new PolicyValidationException("maskType must be NULL or PARTIAL when effect is MASK");
            }
        } else if (maskValue != null) {
            throw new PolicyValidationException("maskType must be empty when effect is DENY");
        }

        if ("USER".equals(subjectType) || "ROLE".equals(subjectType)) {
            subjectId = normalizeNumericSubjectId(subjectId, subjectType);
        } else {
            subjectId = normalizeOrgNodeSubjectId(subjectId);
        }
        resourceId = normalizeResourceId(resourceId, resourceType);

        if (!referenceValidator.subjectExists(subjectType, subjectId)) {
            throw new PolicyValidationException(
                    "subject " + subjectType + " " + subjectId + " does not exist");
        }
        if (!referenceValidator.resourceExists(resourceType, resourceId)) {
            throw new PolicyValidationException(
                    "resource " + resourceType + " " + resourceId + " does not exist");
        }

        boolean enabled = request.enabled() == null || request.enabled();
        return new ValidatedPolicy(
                subjectType, subjectId, resourceType, resourceId, action, effect, maskType, enabled);
    }

    private static void requireOneOf(String value, List<String> allowed, String field) {
        if (!allowed.contains(value)) {
            throw new PolicyValidationException(
                    field + " must be one of " + String.join(", ", allowed));
        }
    }

    private static String normalizeNumericSubjectId(String subjectId, String subjectType) {
        boolean digits = !subjectId.isEmpty()
                && subjectId.chars().allMatch(ch -> ch >= '0' && ch <= '9');
        if (digits) {
            try {
                long id = Long.parseLong(subjectId);
                if (id > 0) {
                    return Long.toString(id);
                }
            } catch (NumberFormatException ignored) {
                // Fall through to the validation error below.
            }
        }
        throw new PolicyValidationException(
                "subjectId must be a positive numeric id for subjectType " + subjectType);
    }

    private static String normalizeOrgNodeSubjectId(String subjectId) {
        String candidate = stripUuidBraces(subjectId);
        if (UUID_PATTERN.matcher(candidate).matches()) {
            return UUID.fromString(candidate).toString();
        }
        return subjectId;
    }

    private static String normalizeResourceId(String resourceId, String resourceType) {
        String candidate = stripUuidBraces(resourceId);
        if (!UUID_PATTERN.matcher(candidate).matches()) {
            throw new PolicyValidationException(
                    "resourceId must be a UUID for resourceType " + resourceType);
        }
        return UUID.fromString(candidate).toString();
    }

    private static String stripUuidBraces(String value) {
        String candidate = value.trim();
        if (candidate.length() > 2 && candidate.startsWith("{") && candidate.endsWith("}")) {
            candidate = candidate.substring(1, candidate.length() - 1).trim();
        }
        return candidate;
    }

    private static void apply(DataPermissionPolicy policy, ValidatedPolicy validated) {
        policy.setSubjectType(validated.subjectType());
        policy.setSubjectId(validated.subjectId());
        policy.setResourceType(validated.resourceType());
        policy.setResourceId(validated.resourceId());
        policy.setAction(validated.action());
        policy.setEffect(validated.effect());
        policy.setMaskType(validated.maskType());
        policy.setEnabled(validated.enabled());
    }

    private void recordAudit(
            String actor,
            String action,
            DataPermissionPolicy policy,
            String clientIp,
            String requestId) {
        String detail = "subjectType=" + policy.getSubjectType()
                + " subjectId=" + policy.getSubjectId()
                + " resourceType=" + policy.getResourceType()
                + " resourceId=" + policy.getResourceId()
                + " action=" + policy.getAction()
                + " effect=" + (policy.getEffect() == null ? null : policy.getEffect().name())
                + " maskType=" + (policy.getMaskType() == null ? null : policy.getMaskType().name())
                + " enabled=" + policy.isEnabled();
        auditService.record(new AuditEvent(
                actor,
                action,
                AUDIT_RESOURCE_TYPE,
                policy.getId() == null ? null : String.valueOf(policy.getId()),
                AuditResult.SUCCESS,
                requestId,
                clientIp,
                detail));
    }

    private static String currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return UNKNOWN_ACTOR;
        }
        String name = authentication.getName();
        return name == null || name.isBlank() ? UNKNOWN_ACTOR : name;
    }

    private static void requirePage(int page, int size) {
        if (page < 1) {
            throw new PolicyValidationException("page must be at least 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new PolicyValidationException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
    }

    private static String text(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new PolicyValidationException(field + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new PolicyValidationException(field + " must be at most " + maxLength + " characters");
        }
        return trimmed;
    }

    private static String code(String value, String field, int maxLength) {
        return text(value, field, maxLength).toUpperCase(Locale.ROOT);
    }

    private static String codeFilter(String value) {
        String trimmed = trimToNull(value);
        return trimmed == null ? null : trimmed.toUpperCase(Locale.ROOT);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record ValidatedPolicy(
            String subjectType,
            String subjectId,
            String resourceType,
            String resourceId,
            String action,
            PolicyEffect effect,
            MaskType maskType,
            boolean enabled) {
    }
}
