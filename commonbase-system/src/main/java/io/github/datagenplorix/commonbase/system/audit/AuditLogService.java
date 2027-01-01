package io.github.datagenplorix.commonbase.system.audit;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.PageResult;

/**
 * Read-only audit log queries used by the system management UI.
 */
@Service
public class AuditLogService {

    private final AuditLogRepository repository;

    public AuditLogService(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public PageResult<AuditLogView> search(
            String actor,
            String action,
            Instant from,
            Instant to,
            int page,
            int size) {
        PageResult.requireValidPage(page, size);
        if (from != null && to != null && from.isAfter(to)) {
            throw new BadRequestException("from must not be after to");
        }
        String actorKeyword = actor == null ? null : actor.trim();
        String actionKeyword = action == null ? null : action.trim();
        Specification<AuditLog> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (actorKeyword != null && !actorKeyword.isEmpty()) {
                String pattern = "%" + escapeLike(actorKeyword.toLowerCase(Locale.ROOT)) + "%";
                predicates.add(builder.like(builder.lower(root.get("actor")), pattern, '\\'));
            }
            if (actionKeyword != null && !actionKeyword.isEmpty()) {
                predicates.add(builder.equal(root.get("action"), actionKeyword));
            }
            if (from != null) {
                predicates.add(builder.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (to != null) {
                predicates.add(builder.lessThanOrEqualTo(root.get("createdAt"), to));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<AuditLog> result = repository.findAll(
                specification,
                PageRequest.of(page - 1, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        List<AuditLogView> items = result.getContent().stream().map(AuditLogService::toView).toList();
        return new PageResult<>(items, result.getTotalElements(), page, size);
    }

    private static AuditLogView toView(AuditLog log) {
        return new AuditLogView(
                log.getId(),
                log.getActor(),
                log.getAction(),
                log.getResourceType(),
                log.getResourceId(),
                log.getResult(),
                log.getRequestId(),
                log.getIp(),
                log.getDetail(),
                log.getCreatedAt());
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
