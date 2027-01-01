package io.github.datagenplorix.commonbase.scheduler.persistence;

import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskDefinitionRepository extends JpaRepository<TaskDefinitionEntity, Long> {

    Optional<TaskDefinitionEntity> findByCode(String code);

    boolean existsByCode(String code);

    /**
     * Locks the task row so concurrent run creation and task updates for the
     * same task serialize (used for DISALLOW concurrency checks).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TaskDefinitionEntity t where t.code = :code")
    Optional<TaskDefinitionEntity> findByCodeForUpdate(@Param("code") String code);

    /**
     * Locks the task row by primary key. Task deletion uses the same row lock
     * order as manual/cron trigger creation so no run can be created between
     * the active-run check and the delete.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TaskDefinitionEntity t where t.id = :id")
    Optional<TaskDefinitionEntity> findByIdForUpdate(@Param("id") long id);

    @Query("select t from TaskDefinitionEntity t "
            + "where lower(t.code) like lower(concat('%', :keyword, '%')) "
            + "or lower(t.name) like lower(concat('%', :keyword, '%'))")
    Page<TaskDefinitionEntity> search(@Param("keyword") String keyword, Pageable pageable);
}
