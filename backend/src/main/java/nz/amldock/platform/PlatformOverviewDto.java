package nz.amldock.platform;

import java.util.List;
import java.util.Map;

/**
 * The platform console's overview: AMLDOCK as a whole, across every reporting entity. Counts
 * only — nothing here names a person or reads a deal.
 *
 * @param dealsByStatus deal count per status name; statuses with no deals are absent
 */
public record PlatformOverviewDto(
        Entities entities,
        Users users,
        long dealsTotal,
        Map<String, Long> dealsByStatus,
        long openQueries,
        Training training,
        List<EntityRow> entityRows
) {
    public record Entities(long total, long active, long branches, long activeBranches) {}

    /**
     * @param accounts           every account but the platform's own
     * @param activeAccounts     those active somewhere
     * @param activeSeatsByRole  people holding an active seat, per role (someone in two entities as
     *                           the same role counts once)
     */
    public record Users(long accounts, long activeAccounts, Map<String, Long> activeSeatsByRole) {}

    /** AMLDOCK training only — the courses and sessions set from the console. */
    public record Training(long courses, long sessions,
                           long courseAssignments, long coursesPassed,
                           long sessionAssignments, long sessionsAttended) {}

    /** One reporting entity. {@code openDeals} are those not yet signed off: new, in review or on hold. */
    public record EntityRow(Long id, String publicId, String name, String country, boolean active,
                            long activeBranches, long activeUsers, long deals, long openDeals) {}
}
