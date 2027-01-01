package io.github.datagenplorix.commonbase.analytics.cube;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CubeRepository extends JpaRepository<Cube, UUID>, JpaSpecificationExecutor<Cube> {

    boolean existsByCode(String code);

    /**
     * Locks the cube row for update. Dimension and measure names are unique
     * across both child tables (case-insensitively) in the application while
     * the V6 unique constraints are per table and case-sensitive; serializing
     * writes per cube prevents two concurrent updates from inserting duplicate
     * or case-variant names.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Cube c where c.id = :id")
    Optional<Cube> findByIdForUpdate(@Param("id") UUID id);
}
