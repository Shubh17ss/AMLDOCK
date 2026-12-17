package nz.amldock.pep.dto;

import java.util.List;
import java.util.Map;

/**
 * The OpenSanctions record behind a match, arranged around the reviewer's question: why is this
 * person on the list, and who says so.
 *
 * @param summary    why the record is on a watchlist, in plain sentences a reviewer can read
 *                   without knowing how screening works. Shown first; the rest is detail.
 * @param positions  offices held, newest first, each marked current or former
 * @param sanctions  designations, with the authority, program and reason
 * @param relations  family and associates on the record; this is how a relative or close associate
 *                   of a PEP comes to be flagged
 * @param sources    each dataset the record draws on, in words
 * @param provenance for a few key facts about the person, which datasets assert each value; keyed
 *                   by property ({@code birthDate}, {@code nationality}, ...). Offices and
 *                   designations carry their own {@code sources} instead.
 */
public record PepDossierDto(
        String id,
        String caption,
        String schema,
        Identity identity,
        List<Position> positions,
        List<Sanction> sanctions,
        List<Relation> relations,
        List<Source> sources,
        Map<String, List<Provenance>> provenance,
        List<Link> links,
        String firstSeen,
        String lastChange,
        List<String> summary) {

    public record Identity(
            List<String> names,
            List<String> aliases,
            List<String> birthDates,
            List<String> birthPlaces,
            List<String> nationalities,
            List<String> citizenships,
            List<String> countries,
            List<String> gender,
            List<String> political,
            List<String> education,
            List<String> notes,
            List<String> topics) {
    }

    public record Position(
            String title,
            String organization,
            List<String> countries,
            String subnationalArea,
            String startDate,
            String endDate,
            String status,
            String constituency,
            String politicalGroup,
            /** True while held, false once ended, null when the record does not say. */
            Boolean current,
            /** The datasets that list this office, in words. */
            List<String> sources) {
    }

    public record Sanction(
            String authority,
            String program,
            String reason,
            /** The source's own account of the listing, e.g. an order's particulars. */
            String description,
            /** When listed: the listing date, else the date the source gives the record. */
            String listingDate,
            String startDate,
            String endDate,
            String provisions,
            String status,
            /** Free text on how long it runs, e.g. "REVOKED ON 19.08.2020". */
            String duration,
            String sourceUrl,
            List<String> sources) {
    }

    public record Relation(String relationship, String name, List<String> topics) {
    }

    public record Source(String name, String title, String publisher, String summary, String url) {
    }

    public record Provenance(String value, List<String> sources, String firstSeen) {
    }

    public record Link(String label, String url) {
    }
}
