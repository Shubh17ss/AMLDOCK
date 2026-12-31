package nz.amldock.eiv.dto;

import java.util.List;

/**
 * One owner's remote identity checks.
 *
 * @param enabled       whether links can be made in this environment at all
 * @param canCreateLink whether this reader may make one for this owner now
 * @param latest        the newest of {@code history}, or null
 */
public record EivViewDto(boolean enabled, boolean canCreateLink, EivCheckDto latest, List<EivCheckDto> history) {}
