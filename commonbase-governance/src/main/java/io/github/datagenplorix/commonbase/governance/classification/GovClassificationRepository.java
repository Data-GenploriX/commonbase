package io.github.datagenplorix.commonbase.governance.classification;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface GovClassificationRepository
        extends JpaRepository<GovClassification, Long>, JpaSpecificationExecutor<GovClassification> {

    boolean existsByCode(String code);

    boolean existsByCodeAndIdNot(String code, Long id);
}
