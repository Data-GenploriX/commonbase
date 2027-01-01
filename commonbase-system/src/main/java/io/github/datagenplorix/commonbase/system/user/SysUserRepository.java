package io.github.datagenplorix.commonbase.system.user;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface SysUserRepository extends JpaRepository<SysUser, Long>, JpaSpecificationExecutor<SysUser> {

    Optional<SysUser> findByUsername(String username);

    boolean existsByUsername(String username);

    /**
     * Number of enabled users holding the enabled ADMIN role. Used to keep at
     * least one enabled administrator in the system.
     */
    @Query("""
            select count(distinct u.id)
            from SysUser u
            join u.roles r
            where u.enabled = true and r.enabled = true and r.code = 'ADMIN'
            """)
    long countEnabledAdmins();
}
