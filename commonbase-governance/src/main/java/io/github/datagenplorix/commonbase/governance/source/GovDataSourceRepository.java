package io.github.datagenplorix.commonbase.governance.source;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface GovDataSourceRepository
        extends JpaRepository<GovDataSource, Long>, JpaSpecificationExecutor<GovDataSource> {

    Optional<GovDataSource> findByCode(String code);

    boolean existsByCode(String code);
}
