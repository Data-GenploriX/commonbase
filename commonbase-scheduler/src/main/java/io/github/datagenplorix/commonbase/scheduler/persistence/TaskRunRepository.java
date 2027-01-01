package io.github.datagenplorix.commonbase.scheduler.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import io.github.datagenplorix.commonbase.scheduler.api.TaskStatus;

public interface TaskRunRepository extends JpaRepository<TaskRunEntity, Long> {

    Optional<TaskRunEntity> findByRunId(UUID runId);

    boolean existsByIdempotencyKey(String idempotencyKey);

    boolean existsByTaskCodeAndStatusIn(String taskCode, Collection<TaskStatus> statuses);

    List<TaskRunEntity> findByStatusInAndCreatedAtBefore(Collection<TaskStatus> statuses, Instant createdAt);

    List<TaskRunEntity> findByStatusInAndUpdatedAtBefore(Collection<TaskStatus> statuses, Instant updatedAt);

    List<TaskRunEntity> findByTaskCode(String taskCode);

    List<TaskRunEntity> findByTaskCodeOrderByCreatedAtDescIdDesc(String taskCode);

    Page<TaskRunEntity> findByTaskCode(String taskCode, Pageable pageable);

    Page<TaskRunEntity> findByStatus(TaskStatus status, Pageable pageable);

    Page<TaskRunEntity> findByTaskCodeAndStatus(String taskCode, TaskStatus status, Pageable pageable);

    List<TaskRunEntity> findByTaskCodeAndStatus(String taskCode, TaskStatus status);
}
