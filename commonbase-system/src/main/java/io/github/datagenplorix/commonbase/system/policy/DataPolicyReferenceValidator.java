package io.github.datagenplorix.commonbase.system.policy;

import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Validates that a data policy references an existing subject and resource.
 *
 * <p>{@code USER}/{@code ROLE} subjects are checked against {@code sys_user} /
 * {@code sys_role} with {@link JdbcTemplate}; {@code ORG_NODE} subjects are
 * provider-defined and cannot be checked here. Resource existence is delegated
 * to the optional {@link DataPolicyResourceValidator} beans.</p>
 */
@Component
public class DataPolicyReferenceValidator {

    private static final String USER_EXISTS_SQL = "SELECT COUNT(*) FROM sys_user WHERE id = ?";
    private static final String ROLE_EXISTS_SQL = "SELECT COUNT(*) FROM sys_role WHERE id = ?";

    private final JdbcTemplate jdbcTemplate;
    private final List<DataPolicyResourceValidator> resourceValidators;

    @Autowired
    public DataPolicyReferenceValidator(
            JdbcTemplate jdbcTemplate,
            ObjectProvider<DataPolicyResourceValidator> resourceValidators) {
        this(jdbcTemplate, resourceValidators.orderedStream().toList());
    }

    DataPolicyReferenceValidator(
            JdbcTemplate jdbcTemplate,
            List<DataPolicyResourceValidator> resourceValidators) {
        this.jdbcTemplate = jdbcTemplate;
        this.resourceValidators = List.copyOf(resourceValidators);
    }

    public boolean subjectExists(String subjectType, String subjectId) {
        String type = subjectType == null ? "" : subjectType.trim().toUpperCase(Locale.ROOT);
        if ("ORG_NODE".equals(type)) {
            // Organization tree nodes are provider-defined; the system module stores no org tables.
            return true;
        }
        long id;
        try {
            id = Long.parseLong(subjectId);
        } catch (NumberFormatException exception) {
            return false;
        }
        if ("USER".equals(type)) {
            return count(USER_EXISTS_SQL, id) > 0;
        }
        if ("ROLE".equals(type)) {
            return count(ROLE_EXISTS_SQL, id) > 0;
        }
        return false;
    }

    public boolean resourceExists(String resourceType, String resourceId) {
        boolean supported = false;
        for (DataPolicyResourceValidator validator : resourceValidators) {
            if (!validator.supports(resourceType)) {
                continue;
            }
            supported = true;
            if (validator.exists(resourceType, resourceId)) {
                return true;
            }
        }
        // The SPI is optional: without a validator only the UUID format was checked.
        return !supported;
    }

    private long count(String sql, long id) {
        Long count = jdbcTemplate.queryForObject(sql, Long.class, id);
        return count == null ? 0L : count;
    }
}
