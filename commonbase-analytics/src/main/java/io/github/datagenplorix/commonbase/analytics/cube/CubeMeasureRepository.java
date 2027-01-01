package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CubeMeasureRepository extends JpaRepository<CubeMeasure, UUID> {

    List<CubeMeasure> findByCubeIdOrderByOrdinalPositionAscNameAsc(UUID cubeId);

    long countByCubeId(UUID cubeId);
}
