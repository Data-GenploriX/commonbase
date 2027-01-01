package io.github.datagenplorix.commonbase.scheduler.persistence;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TaskRunLogRepository extends JpaRepository<TaskRunLogEntity, Long> {

    Page<TaskRunLogEntity> findByRunIdOrderByIdAsc(UUID runId, Pageable pageable);

    List<TaskRunLogEntity> findByRunIdOrderByIdAsc(UUID runId);
}
