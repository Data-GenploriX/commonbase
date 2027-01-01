package io.github.datagenplorix.commonbase.system.resource;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SysResourceRepository extends JpaRepository<SysResource, Long> {

    Optional<SysResource> findByCode(String code);

    boolean existsByCode(String code);

    boolean existsByParentId(Long parentId);

    List<SysResource> findAllByOrderBySortOrderAscIdAsc();

    List<SysResource> findByTypeAndEnabledTrueOrderBySortOrderAscIdAsc(String type);

    List<SysResource> findAllByEnabledTrue();
}
