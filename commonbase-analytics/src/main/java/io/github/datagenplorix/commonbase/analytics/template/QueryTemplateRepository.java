package io.github.datagenplorix.commonbase.analytics.template;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface QueryTemplateRepository
        extends JpaRepository<QueryTemplate, UUID>, JpaSpecificationExecutor<QueryTemplate> {

    boolean existsByDatasetIdAndName(UUID datasetId, String name);

    boolean existsByDatasetIdAndNameAndIdNot(UUID datasetId, String name, UUID id);

    long countByDatasetId(UUID datasetId);

    void deleteByDatasetId(UUID datasetId);
}
