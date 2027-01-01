package io.github.datagenplorix.commonbase.system.role;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SysRoleRepository extends JpaRepository<SysRole, Long> {

    Optional<SysRole> findByCode(String code);

    /**
     * Locks the role row for the current transaction. User writes acquire the
     * ADMIN role lock first so the "at least one enabled ADMIN" check and the
     * mutation it protects cannot interleave with another admin mutation.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from SysRole r where r.code = :code")
    Optional<SysRole> findByCodeForUpdate(@Param("code") String code);

    boolean existsByCode(String code);

    List<SysRole> findAllByOrderByIdAsc();
}
