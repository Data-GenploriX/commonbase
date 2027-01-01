package io.github.datagenplorix.commonbase.analytics.query;

import java.util.UUID;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.analytics.dataset.DatasetRepository;
import io.github.datagenplorix.commonbase.system.policy.DataPolicyResourceValidator;

/**
 * Resolves {@code DATASET} data policy references against {@code ana_dataset}.
 */
@Component
public class DatasetDataPolicyResourceValidator implements DataPolicyResourceValidator {

    private final DatasetRepository datasetRepository;

    public DatasetDataPolicyResourceValidator(DatasetRepository datasetRepository) {
        this.datasetRepository = datasetRepository;
    }

    @Override
    public boolean supports(String resourceType) {
        return "DATASET".equals(resourceType);
    }

    @Override
    public boolean exists(String resourceType, String resourceId) {
        try {
            return datasetRepository.existsById(UUID.fromString(resourceId));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
