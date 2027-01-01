package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface DashboardRepository
        extends JpaRepository<Dashboard, UUID>, JpaSpecificationExecutor<Dashboard> {

    boolean existsByCode(String code);
}
