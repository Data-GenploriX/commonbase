package io.github.datagenplorix.commonbase.governance.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GovColumnRepository extends JpaRepository<GovColumn, UUID> {

    List<GovColumn> findByAssetIdOrderByOrdinalPositionAscNameAsc(UUID assetId);

    List<GovColumn> findByAssetIdIn(Collection<UUID> assetIds);

    Optional<GovColumn> findByAssetIdAndName(UUID assetId, String name);

    boolean existsByAssetIdAndName(UUID assetId, String name);

    @Query("select c.assetId as assetId, count(c) as total from GovColumn c "
            + "where c.assetId in :assetIds group by c.assetId")
    List<AssetColumnCount> countByAssetIds(@Param("assetIds") Collection<UUID> assetIds);

    interface AssetColumnCount {

        UUID getAssetId();

        long getTotal();
    }
}
