package io.github.datagenplorix.commonbase.governance.metadata;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GovMetadataSyncRunRepository extends JpaRepository<GovMetadataSyncRun, Long> {

    Page<GovMetadataSyncRun> findBySourceId(Long sourceId, Pageable pageable);

    List<GovMetadataSyncRun> findByStatus(String status);

    List<GovMetadataSyncRun> findBySourceIdAndStatus(Long sourceId, String status);
}
