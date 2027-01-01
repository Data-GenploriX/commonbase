package io.github.datagenplorix.commonbase.system.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.datagenplorix.commonbase.analytics.dataset.DatasetRepository;
import io.github.datagenplorix.commonbase.analytics.query.DatasetDataPolicyResourceValidator;
import io.github.datagenplorix.commonbase.governance.catalog.GovAssetRepository;
import io.github.datagenplorix.commonbase.governance.catalog.GovColumnRepository;
import io.github.datagenplorix.commonbase.governance.catalog.GovernanceDataPolicyResourceValidator;

class CrossModulePolicyResourceValidatorTest {

    private static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Test
    void datasetValidatorUsesDatasetRepository() {
        DatasetRepository repository = mock(DatasetRepository.class);
        when(repository.existsById(ID)).thenReturn(true);
        DatasetDataPolicyResourceValidator validator = new DatasetDataPolicyResourceValidator(repository);

        assertThat(validator.supports("DATASET")).isTrue();
        assertThat(validator.supports("TABLE")).isFalse();
        assertThat(validator.exists("DATASET", ID.toString())).isTrue();
        assertThat(validator.exists("DATASET", "not-a-uuid")).isFalse();
        verify(repository).existsById(ID);
    }

    @Test
    void governanceValidatorResolvesAssetsAndColumns() {
        GovAssetRepository assetRepository = mock(GovAssetRepository.class);
        GovColumnRepository columnRepository = mock(GovColumnRepository.class);
        when(assetRepository.existsById(ID)).thenReturn(true);
        when(columnRepository.existsById(ID)).thenReturn(false);
        GovernanceDataPolicyResourceValidator validator =
                new GovernanceDataPolicyResourceValidator(assetRepository, columnRepository);

        assertThat(validator.supports("TABLE")).isTrue();
        assertThat(validator.supports("COLUMN")).isTrue();
        assertThat(validator.supports("DATASET")).isFalse();
        assertThat(validator.exists("TABLE", ID.toString())).isTrue();
        assertThat(validator.exists("COLUMN", ID.toString())).isFalse();
        assertThat(validator.exists("DATASET", ID.toString())).isFalse();
        assertThat(validator.exists("TABLE", "not-a-uuid")).isFalse();
        verify(assetRepository).existsById(ID);
        verify(columnRepository).existsById(ID);
    }

    @Test
    void governanceValidatorDoesNotQueryAssetRepositoryForColumns() {
        GovAssetRepository assetRepository = mock(GovAssetRepository.class);
        GovColumnRepository columnRepository = mock(GovColumnRepository.class);
        GovernanceDataPolicyResourceValidator validator =
                new GovernanceDataPolicyResourceValidator(assetRepository, columnRepository);

        assertThat(validator.exists("COLUMN", "not-a-uuid")).isFalse();
        verifyNoInteractions(assetRepository, columnRepository);
    }
}
