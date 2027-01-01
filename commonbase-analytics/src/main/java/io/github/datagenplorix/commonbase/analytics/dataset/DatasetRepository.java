package io.github.datagenplorix.commonbase.analytics.dataset;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DatasetRepository extends JpaRepository<Dataset, UUID>, JpaSpecificationExecutor<Dataset> {

    boolean existsByCode(String code);

    /**
     * Locks the dataset row for update. Field synchronization checks field
     * names case-insensitively in the application while V6's unique constraint
     * is case-sensitive; serializing writes per dataset prevents two
     * concurrent updates from inserting case-variant duplicates (for example
     * "Code" and "code").
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Dataset d where d.id = :id")
    Optional<Dataset> findByIdForUpdate(@Param("id") UUID id);
}
