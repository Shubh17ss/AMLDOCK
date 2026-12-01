package nz.amldock.notification;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DealNotificationPreferenceRepository
        extends JpaRepository<DealNotificationPreference, Long> {

    List<DealNotificationPreference> findByAppUserId(Long appUserId);

    List<DealNotificationPreference> findByAppUserIdIn(Collection<Long> appUserIds);

    Optional<DealNotificationPreference> findByAppUserIdAndFirmBranchIdAndEventType(
            Long appUserId, Long firmBranchId, DealNotificationEvent eventType);

    /**
     * Everyone who could be told about an event on this branch, with their stored preference or
     * NULL where they have never set one.
     *
     * <p>The caller applies {@link NotificationDefaults} to the NULLs. The role-default matrix
     * lives in Java and is deliberately not transcribed here, where it would be a second thing to
     * keep right.
     *
     * <p><strong>This is the send-time twin of {@code DealLifecycleService.assertCanRead}</strong>
     * — see that method for the canonical statement of the rule, and keep the two in step. A
     * subscriber must never be mailed about a deal they could not open. The role list is also
     * mirrored in {@link NotificationEligibility} and in {@code frontend/src/auth/roles.js}.
     *
     * <p>Preferences are already branch-keyed, so the branch column has done most of the scoping
     * by the time this runs; the agents-hear-only-about-their-deals rule is the one piece that
     * cannot be, and is the last predicate below. "Their deals" means the ones they created or were
     * added to ({@code deal_user}), exactly as {@code assertCanRead} grants. Added agents are always
     * from the deal's own branch ({@code DealUserService}), so the branch predicate still holds.
     *
     * <p>Role and placement are the recipient's membership in the deal's entity, not their account's
     * home: an officer serving two entities is mailed about both, each as what they are there.
     *
     * <p>{@code b.is_active} and {@code f.is_active} matter: neither branch nor firm deactivation
     * cascades anywhere today, so without them a dormant branch would keep sending mail.
     */
    @Query(value = """
            SELECT u.id        AS userId,
                   u.email     AS email,
                   u.full_name AS fullName,
                   m.role      AS role,
                   p.enabled   AS enabled
              FROM app_user u
              JOIN firm_branch b      ON b.id = :branchId
              JOIN real_estate_firm f ON f.id = b.real_estate_firm_id
              JOIN firm_membership m  ON m.app_user_id = u.id
                                     AND m.real_estate_firm_id = f.id
                                     AND m.is_active
              LEFT JOIN deal_notification_preference p
                     ON p.app_user_id = u.id
                    AND p.firm_branch_id = b.id
                    AND p.event_type = :eventType
             WHERE u.is_active
               AND b.is_active
               AND f.is_active
               AND m.role IN ('AGENT','AGENT_PA','ADMIN','SALES_MANAGER','AUDIT','FINANCE',
                              'AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER')
               AND (
                     (m.role IN ('ADMIN','SALES_MANAGER','AGENT','AGENT_PA','AUDIT','FINANCE')
                        AND m.firm_branch_id = b.id)
                  OR m.role IN ('AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER')
                   )
               AND (m.role NOT IN ('AGENT','AGENT_PA')
                    OR u.id = :dealCreatorId
                    OR EXISTS (SELECT 1 FROM deal_user du
                                WHERE du.deal_id = :dealId AND du.user_id = u.id))
               AND u.id <> :actorUserId
             ORDER BY u.id
            """, nativeQuery = true)
    List<RecipientCandidate> findRecipientCandidates(@Param("branchId") Long branchId,
                                                     @Param("dealId") Long dealId,
                                                     @Param("eventType") String eventType,
                                                     @Param("dealCreatorId") Long dealCreatorId,
                                                     @Param("actorUserId") Long actorUserId);

    /** Projection for {@link #findRecipientCandidates}. {@code enabled} is null when unset. */
    interface RecipientCandidate {
        Long getUserId();
        String getEmail();
        String getFullName();
        String getRole();
        Boolean getEnabled();
    }
}
