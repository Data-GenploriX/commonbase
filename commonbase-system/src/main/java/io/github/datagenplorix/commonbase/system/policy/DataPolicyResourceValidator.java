package io.github.datagenplorix.commonbase.system.policy;

/**
 * Optional SPI for checking that a data policy resource reference exists.
 *
 * <p>The system module owns the policy model and cannot see analytics or
 * governance tables. Modules that own data resources contribute validators as
 * ordinary Spring beans: analytics resolves {@code DATASET} ids and governance
 * resolves {@code TABLE}/{@code COLUMN} ids. The ids passed to {@link #exists}
 * are already canonical lowercase UUID strings.</p>
 *
 * <p>When no validator supports a resource type the existence check is skipped
 * (the reference still has to be a valid UUID); this keeps the SPI optional for
 * deployments and tests that assemble only a subset of the modules.</p>
 */
public interface DataPolicyResourceValidator {

    /**
     * @param resourceType canonical resource type ({@code DATASET}, {@code TABLE} or {@code COLUMN})
     * @return whether this validator can resolve that resource type
     */
    boolean supports(String resourceType);

    /**
     * @param resourceType canonical resource type
     * @param resourceId   canonical lowercase UUID of the resource
     * @return true when the referenced resource exists
     */
    boolean exists(String resourceType, String resourceId);
}
