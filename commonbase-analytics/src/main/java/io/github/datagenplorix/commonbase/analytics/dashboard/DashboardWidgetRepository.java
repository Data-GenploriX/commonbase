package io.github.datagenplorix.commonbase.analytics.dashboard;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DashboardWidgetRepository extends JpaRepository<DashboardWidget, UUID> {

    List<DashboardWidget> findByDashboardIdOrderByPositionYAscPositionXAscIdAsc(UUID dashboardId);

    long countByDashboardId(UUID dashboardId);
}
