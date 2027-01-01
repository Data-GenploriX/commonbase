package io.github.datagenplorix.commonbase.system.policy;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Default resolver backed by {@code sys_user}, {@code sys_user_role} and
 * {@code sys_role}. It reads the system tables directly with {@link JdbcTemplate}
 * so it does not depend on IAM service classes.
 *
 * <p>The user subject uses the numeric user id, and only enabled roles
 * contribute {@code ROLE} subjects.</p>
 */
@Service
public class DefaultPermissionSubjectResolver implements PermissionSubjectResolver {

    private static final String FIND_USER_IDS_SQL = "SELECT id FROM sys_user WHERE username = ?";
    private static final String FIND_ENABLED_ROLE_IDS_SQL = """
            SELECT r.id
            FROM sys_role r
            JOIN sys_user_role ur ON ur.role_id = r.id
            WHERE ur.user_id = ? AND r.enabled = TRUE
            ORDER BY r.id
            """;

    private final JdbcTemplate jdbcTemplate;

    public DefaultPermissionSubjectResolver(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Set<PolicySubject> resolve(String username) {
        if (username == null || username.isBlank()) {
            return Set.of();
        }
        List<Long> userIds = jdbcTemplate.query(
                FIND_USER_IDS_SQL,
                (resultSet, rowNum) -> resultSet.getLong(1),
                username.trim());
        if (userIds.isEmpty()) {
            return Set.of();
        }
        long userId = userIds.get(0);
        Set<PolicySubject> subjects = new LinkedHashSet<>();
        subjects.add(new PolicySubject("USER", String.valueOf(userId)));
        List<Long> roleIds = jdbcTemplate.queryForList(FIND_ENABLED_ROLE_IDS_SQL, Long.class, userId);
        for (Long roleId : roleIds) {
            subjects.add(new PolicySubject("ROLE", String.valueOf(roleId)));
        }
        return Collections.unmodifiableSet(subjects);
    }
}
