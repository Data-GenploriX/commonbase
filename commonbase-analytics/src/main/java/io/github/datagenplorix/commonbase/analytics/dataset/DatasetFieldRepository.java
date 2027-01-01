package io.github.datagenplorix.commonbase.analytics.dataset;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DatasetFieldRepository extends JpaRepository<DatasetField, UUID> {

    List<DatasetField> findByDatasetIdOrderByOrdinalPositionAscNameAsc(UUID datasetId);

    long countByDatasetId(UUID datasetId);

    void deleteByDatasetId(UUID datasetId);
}
