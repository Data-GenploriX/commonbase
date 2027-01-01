package io.github.datagenplorix.commonbase.governance.catalog;

import java.util.UUID;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.system.policy.DataPolicyResourceValidator;

/**
 * Resolves {@code TABLE} data policy references against {@code gov_asset} and
 * {@code COLUMN} references against {@code gov_column}.
 */
@Component
public class GovernanceDataPolicyResourceValidator implements DataPolicyResourceValidator {

    private final GovAssetRepository assetRepository;
    private final GovColumnRepository columnRepository;

    public GovernanceDataPolicyResourceValidator(
            GovAssetRepository assetRepository,
            GovColumnRepository columnRepository) {
        this.assetRepository = assetRepository;
        this.columnRepository = columnRepository;
    }

    @Override
    public boolean supports(String resourceType) {
        return "TABLE".equals(resourceType) || "COLUMN".equals(resourceType);
    }

    @Override
    public boolean exists(String resourceType, String resourceId) {
        UUID id;
        try {
            id = UUID.fromString(resourceId);
        } catch (IllegalArgumentException exception) {
            return false;
        }
        return switch (resourceType) {
            case "TABLE" -> assetRepository.existsById(id);
            case "COLUMN" -> columnRepository.existsById(id);
            default -> false;
        };
    }
}
