package io.github.datagenplorix.commonbase.system.policy;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DataPermissionPolicyRepository
        extends JpaRepository<DataPermissionPolicy, Long>, JpaSpecificationExecutor<DataPermissionPolicy> {

    /**
     * Candidate policies for an evaluation. The query narrows by action and the
     * resources on the path; the evaluator applies the exact resource pair and
     * subject matching in memory because subject types are extensible.
     */
    @Query("""
            select p from DataPermissionPolicy p
            where p.enabled = true
              and p.action = :action
              and p.resourceType in :resourceTypes
              and p.resourceId in :resourceIds
            """)
    List<DataPermissionPolicy> findEnabledCandidates(
            @Param("action") String action,
            @Param("resourceTypes") Collection<String> resourceTypes,
            @Param("resourceIds") Collection<String> resourceIds);

    /**
     * Returns a single SHA-256 hex digest over every policy row and all persisted
     * fields, ordered by id. Any create, update or delete changes the digest, so
     * the evaluator can derive a reliable version without loading the policy
     * table into the JVM on every column evaluation.
     *
     * <p>The encoding is length-prefixed and uses a NULL marker so distinct rows
     * cannot produce the same text. Timestamps are rendered in UTC with
     * microsecond precision. The metadata database is PostgreSQL (see
     * {@code application.yml} and the Quartz PostgreSQL delegate).</p>
     */
    @Query(value = """
            select encode(sha256(convert_to(coalesce(string_agg(
                'I' || length(id::text) || ':' || id::text
                || '|T' || length(subject_type) || ':' || subject_type
                || '|S' || length(subject_id) || ':' || subject_id
                || '|R' || length(resource_type) || ':' || resource_type
                || '|D' || length(resource_id) || ':' || resource_id
                || '|A' || length(action) || ':' || action
                || '|E' || length(effect) || ':' || effect
                || '|M' || case when mask_type is null then 'N'
                    else 'V' || length(mask_type) || ':' || mask_type end
                || '|F' || case when enabled then '1' else '0' end
                || '|CB' || case when created_by is null then 'N'
                    else 'V' || length(created_by) || ':' || created_by end
                || '|CT' || case when created_at is null then 'N'
                    else 'T' || to_char(created_at at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') end
                || '|UB' || case when updated_by is null then 'N'
                    else 'V' || length(updated_by) || ':' || updated_by end
                || '|UT' || case when updated_at is null then 'N'
                    else 'T' || to_char(updated_at at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') end,
                chr(10) order by id), ''), 'UTF8')), 'hex')
            from data_permission_policy
            """, nativeQuery = true)
    String contentDigest();
}
