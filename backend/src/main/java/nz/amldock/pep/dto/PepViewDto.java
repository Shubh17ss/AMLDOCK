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
 */
public record PepViewDto(
        boolean enabled,
        boolean individual,
        List<String> missingFields,
        PepCheckDto latest,
        List<PepCheckDto> history) {
}
