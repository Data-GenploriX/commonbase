package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class DataPolicyReferenceValidatorTest {

    private static final String USER_SQL = "SELECT COUNT(*) FROM sys_user WHERE id = ?";
    private static final String ROLE_SQL = "SELECT COUNT(*) FROM sys_role WHERE id = ?";
    private static final String RESOURCE_ID = "11111111-1111-1111-1111-111111111111";

    @Test
    void userAndRoleSubjectsAreCheckedAgainstSystemTables() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.queryForObject(eq(USER_SQL), eq(Long.class), eq(7L))).thenReturn(1L);
        when(jdbcTemplate.queryForObject(eq(ROLE_SQL), eq(Long.class), eq(8L))).thenReturn(0L);
        DataPolicyReferenceValidator validator = new DataPolicyReferenceValidator(jdbcTemplate, List.of());

        assertThat(validator.subjectExists("USER", "7")).isTrue();
        assertThat(validator.subjectExists("ROLE", "8")).isFalse();
        verify(jdbcTemplate).queryForObject(USER_SQL, Long.class, 7L);
        verify(jdbcTemplate).queryForObject(ROLE_SQL, Long.class, 8L);
    }

    @Test
    void orgNodeSubjectsAreAcceptedWithoutDatabaseLookup() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        DataPolicyReferenceValidator validator = new DataPolicyReferenceValidator(jdbcTemplate, List.of());

        assertThat(validator.subjectExists("ORG_NODE", "org-tree-a:node-1")).isTrue();
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void unknownSubjectTypesAndNonNumericIdsAreRejectedWithoutDatabaseLookup() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        DataPolicyReferenceValidator validator = new DataPolicyReferenceValidator(jdbcTemplate, List.of());

        assertThat(validator.subjectExists("GROUP", "7")).isFalse();
        assertThat(validator.subjectExists("USER", "alice")).isFalse();
        assertThat(validator.subjectExists("ROLE", "9223372036854775808")).isFalse();
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void resourceExistenceIsDelegatedToSupportingValidators() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        DataPolicyResourceValidator datasetValidator = mock(DataPolicyResourceValidator.class);
        DataPolicyResourceValidator governanceValidator = mock(DataPolicyResourceValidator.class);
        when(datasetValidator.supports("DATASET")).thenReturn(true);
        when(datasetValidator.exists("DATASET", RESOURCE_ID)).thenReturn(true);
        when(governanceValidator.supports("TABLE")).thenReturn(true);
        when(governanceValidator.supports("COLUMN")).thenReturn(true);
        when(governanceValidator.exists("TABLE", RESOURCE_ID)).thenReturn(false);
        when(governanceValidator.exists("COLUMN", RESOURCE_ID)).thenReturn(false);
        DataPolicyReferenceValidator validator = new DataPolicyReferenceValidator(
                jdbcTemplate, List.of(datasetValidator, governanceValidator));

        assertThat(validator.resourceExists("DATASET", RESOURCE_ID)).isTrue();
        assertThat(validator.resourceExists("TABLE", RESOURCE_ID)).isFalse();
        assertThat(validator.resourceExists("COLUMN", RESOURCE_ID)).isFalse();
        verify(datasetValidator).exists("DATASET", RESOURCE_ID);
        verify(governanceValidator).exists("TABLE", RESOURCE_ID);
        verify(governanceValidator).exists("COLUMN", RESOURCE_ID);
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void resourceExistenceIsSkippedWhenNoValidatorSupportsTheType() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        DataPolicyResourceValidator datasetValidator = mock(DataPolicyResourceValidator.class);
        when(datasetValidator.supports("DATASET")).thenReturn(true);
        when(datasetValidator.exists("DATASET", RESOURCE_ID)).thenReturn(false);
        DataPolicyReferenceValidator validator = new DataPolicyReferenceValidator(
                jdbcTemplate, List.of(datasetValidator));
        DataPolicyReferenceValidator withoutValidators = new DataPolicyReferenceValidator(jdbcTemplate, List.of());

        assertThat(validator.resourceExists("COLUMN", RESOURCE_ID)).isTrue();
        assertThat(validator.resourceExists("DATASET", RESOURCE_ID)).isFalse();
        assertThat(withoutValidators.resourceExists("TABLE", RESOURCE_ID)).isTrue();
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void anySupportingValidatorCanConfirmExistence() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        DataPolicyResourceValidator first = mock(DataPolicyResourceValidator.class);
        DataPolicyResourceValidator second = mock(DataPolicyResourceValidator.class);
        when(first.supports("COLUMN")).thenReturn(true);
        when(second.supports("COLUMN")).thenReturn(true);
        when(first.exists("COLUMN", RESOURCE_ID)).thenReturn(false);
        when(second.exists("COLUMN", RESOURCE_ID)).thenReturn(true);
        DataPolicyReferenceValidator validator = new DataPolicyReferenceValidator(
                jdbcTemplate, List.of(first, second));

        assertThat(validator.resourceExists("COLUMN", RESOURCE_ID)).isTrue();
        verify(first).exists("COLUMN", RESOURCE_ID);
        verify(second).exists("COLUMN", RESOURCE_ID);
    }
}
