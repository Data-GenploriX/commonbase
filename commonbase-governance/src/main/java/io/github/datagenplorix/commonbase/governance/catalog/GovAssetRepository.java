package io.github.datagenplorix.commonbase.governance.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface GovAssetRepository
        extends JpaRepository<GovAsset, UUID>, JpaSpecificationExecutor<GovAsset> {

    Optional<GovAsset> findBySourceIdAndSchemaNameAndPhysicalName(
            Long sourceId, String schemaName, String physicalName);

    Optional<GovAsset> findByCode(String code);

    List<GovAsset> findBySourceIdAndAssetTypeIn(Long sourceId, Collection<String> assetTypes);

    boolean existsBySourceId(Long sourceId);

    boolean existsByTargetSourceId(Long sourceId);
}
