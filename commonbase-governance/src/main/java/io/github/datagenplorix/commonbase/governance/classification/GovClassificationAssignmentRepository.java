package io.github.datagenplorix.commonbase.governance.classification;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GovClassificationAssignmentRepository
        extends JpaRepository<GovClassificationAssignment, Long> {

    List<GovClassificationAssignment> findByTargetTypeAndTargetId(String targetType, UUID targetId);

    List<GovClassificationAssignment> findByTargetTypeAndTargetIdIn(
            String targetType, Collection<UUID> targetIds);

    boolean existsByClassificationId(Long classificationId);

    @Query("select assignment.targetId from GovClassificationAssignment assignment "
            + "where assignment.targetType = :targetType and assignment.classificationId = :classificationId")
    List<UUID> findTargetIds(
            @Param("targetType") String targetType, @Param("classificationId") Long classificationId);

    @Modifying(flushAutomatically = true)
    @Query("delete from GovClassificationAssignment assignment "
            + "where assignment.targetType = :targetType and assignment.targetId = :targetId")
    void deleteByTarget(@Param("targetType") String targetType, @Param("targetId") UUID targetId);
}
