package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CubeDimensionRepository extends JpaRepository<CubeDimension, UUID> {

    List<CubeDimension> findByCubeIdOrderByOrdinalPositionAscNameAsc(UUID cubeId);

    long countByCubeId(UUID cubeId);
}
