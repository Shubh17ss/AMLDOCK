package nz.amldock.report.dto;

import java.util.List;

/**
 * The owners on the deals created in the window, by owner type: one row per NodeType, in enum
 * order, zeros included, plus the totals.
 *
 * <p>Each owner counts once, however many of those deals it is on. "The same owner" is a shared
 * identity_key, which a copy made with the owner picker inherits from its source; owners typed in
 * separately are not recognised as one. Every kind of owner counts, intermediate companies and
 * trusts included, on both sides of a deal.
 *
 * <p>An owner's type and overseas status are those of its most recent appearance anywhere in the
 * firm: what the owner is now, whatever window is chosen.
 *
 * <p>The PEP checks run on those deals' owners come in the same answer, so the individuals and the
 * checks beside them are always counted over the same deals.
 */
public record OwnerTypeReportDto(List<Row> rows, Row total, PepChecks pepChecks) {

    /**
     * @param ownerType NodeType name, or null on the totals row
     * @param owners    distinct owners of this type
     * @param overseas  of those, overseas residents as at their latest appearance
     */
    public record Row(String ownerType, long owners, long overseas) {
    }

    /**
     * PEP screening runs on the owners of those deals, whenever they ran. Runs, not people: someone
     * screened again, or on two deals, counts each time. Runs still queued, or superseded before
     * they started, answered nothing and are left out.
     *
     * @param total  runs that gave a result: passed plus failed
     * @param passed runs with no match, and failed ones a reviewer has since overridden
     * @param failed runs that matched and still stand
     * @param errors runs that could not complete; not part of the total
     */
    public record PepChecks(long total, long passed, long failed, long errors) {
    }
}
