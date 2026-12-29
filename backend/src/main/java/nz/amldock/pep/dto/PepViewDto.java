package nz.amldock.pep.dto;

import java.util.List;

/**
 * Everything the PEP tab needs about one owner.
 *
 * @param enabled       whether screening is switched on in this environment
 * @param individual    whether the owner is a person; only people are screened
 * @param missingFields the details still needed before a screen can run ({@code name},
 *                      {@code dateOfBirth}, {@code countryOfResidence}); empty when it can
 * @param latest        the run that stands, or null if there has been none
 * @param history       every run, newest first, including the latest
 * @param resultRemoved for a version verified before versions kept PEP results: the owner had been
 *                      screened by then, but was removed from the deal since and the result went with
 *                      them. Only the audit log still has it. Without this, a missing result would
 *                      read as a check nobody did
 * @param maxChecks     how many checks one owner may have
 * @param limitReached  whether this owner has had them all, so no more will run
 * @param outOfDate     whether {@code latest} asked about different details from the ones on record
 *                      now. Normally a change queues a new run at once; at the limit it cannot, and
 *                      an old pass must not read as covering the person as they now are
 */
public record PepViewDto(
        boolean enabled,
        boolean individual,
        List<String> missingFields,
        PepCheckDto latest,
        List<PepCheckDto> history,
        boolean resultRemoved,
        int maxChecks,
        boolean limitReached,
        boolean outOfDate) {
}
