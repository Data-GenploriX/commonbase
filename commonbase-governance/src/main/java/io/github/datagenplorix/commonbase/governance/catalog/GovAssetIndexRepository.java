package io.github.datagenplorix.commonbase.governance.catalog;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GovAssetIndexRepository extends JpaRepository<GovAssetIndex, Long> {

    List<GovAssetIndex> findByAssetIdOrderByPrimaryKeyDescNameAsc(UUID assetId);

    @Modifying(flushAutomatically = true)
    @Query("delete from GovAssetIndex index where index.assetId = :assetId")
    void deleteByAssetId(@Param("assetId") UUID assetId);
}
