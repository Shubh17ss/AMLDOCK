package nz.amldock.pep;

import tools.jackson.databind.JsonNode;
import nz.amldock.pep.dto.PepDossierDto;
import nz.amldock.pep.dto.PepDossierDto.Identity;
import nz.amldock.pep.dto.PepDossierDto.Link;
import nz.amldock.pep.dto.PepDossierDto.Position;
import nz.amldock.pep.dto.PepDossierDto.Provenance;
import nz.amldock.pep.dto.PepDossierDto.Relation;
import nz.amldock.pep.dto.PepDossierDto.Sanction;
import nz.amldock.pep.dto.PepDossierDto.Source;

import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Builds a {@link PepDossierDto} from a nested {@code /entities/{id}} record and its
 * {@code /statements}.
 *
 * <p>Works on the FollowTheMoney model as OpenSanctions nests it: every property is a list, and a
 * property that references another entity holds that entity inline (one level out, two for the
 * in-between entities such as Occupancy and Family) or just its id. A person's offices are
 * {@code positionOccupancies}, each an Occupancy whose {@code post} is the Position; designations
 * are {@code sanctions}; family runs through {@code familyPerson} / {@code familyRelative} and
 * associates through {@code associates} / {@code associations}.
 *
 * <p>Plain code with no Spring and no network, so it can be tested on a fixture record.
 */
final class PepDossierBuilder {

    /** The person facts whose sources the dossier spells out. */
    static final List<String> PROVENANCE_PROPS = List.of("birthDate", "nationality", "citizenship", "topics");

    private static final int LIST_CAP = 12;

    private final PepReferenceData reference;
    private final LocalDate today;

    PepDossierBuilder(PepReferenceData reference, LocalDate today) {
        this.reference = reference;
        this.today = today;
    }

    PepDossierDto build(JsonNode entity, JsonNode statements) {
        JsonNode p = entity.path("properties");
        String id = entity.path("id").asString("");

        Identity identity = new Identity(
                values(p, "name"), cap(concat(values(p, "alias"), values(p, "weakAlias"))),
                values(p, "birthDate"), values(p, "birthPlace"),
                values(p, "nationality"), values(p, "citizenship"), values(p, "country"),
                values(p, "gender"), values(p, "political"), values(p, "education"),
                cap(concat(values(p, "notes"), values(p, "biography"), values(p, "summary"))),
                values(p, "topics"));

        List<Source> sources = new ArrayList<>();
        for (String d : texts(entity.path("datasets"))) {
            PepReferenceData.DatasetInfo info = reference.dataset(d);
            sources.add(new Source(d, info.title(), info.publisher(), info.summary(), safeUrl(info.url())));
        }

        String caption = entity.path("caption").asString(null);
        String schema = entity.path("schema").asString(null);
        List<Position> positions = positions(p);
        List<Sanction> sanctions = sanctions(p);
        List<Relation> relations = relations(p, id);
        List<String> summary = new PepSummaryWriter(today).write(caption, schema, identity.topics(),
                positions, sanctions, relations, identity.notes(),
                sources.stream().map(s -> s.title() != null ? s.title() : s.name()).toList());

        return new PepDossierDto(
                id, caption, schema, identity, positions, sanctions, relations, sources,
                provenance(statements),
                links(p, id),
                entity.path("first_seen").asString(null),
                entity.path("last_change").asString(null),
                summary);
    }

    /* ---------- offices ---------- */

    private List<Position> positions(JsonNode p) {
        List<Position> out = new ArrayList<>();
        for (JsonNode occ : entities(p.path("positionOccupancies"))) {
            JsonNode op = occ.path("properties");
            JsonNode post = entities(op.path("post")).stream().findFirst().orElse(null);
            JsonNode pp = post == null ? null : post.path("properties");
            String title = pp == null ? null : first(pp, "name");
            if (title == null) title = post == null ? null : post.path("caption").asString(null);
            String start = first(op, "startDate");
            String end = first(op, "endDate");
            String status = first(op, "status");
            out.add(new Position(
                    title,
                    pp == null ? null : firstName(pp.path("organization")),
                    pp == null ? List.of() : values(pp, "country"),
                    pp == null ? null : first(pp, "subnationalArea"),
                    start, end, status,
                    first(op, "constituency"),
                    first(op, "politicalGroup"),
                    isCurrent(status, start, end),
                    reference.titlesOf(texts(occ.path("datasets")))));
        }
        // Serving posts first, then those the record does not date, then former ones; within each,
        // the most recent start first.
        out.sort(Comparator.comparingInt((Position pos) -> pos.current() == null ? 1 : pos.current() ? 0 : 2)
                .thenComparing(Position::startDate, Comparator.nullsLast(Comparator.reverseOrder())));
        return out;
    }

    /**
     * Whether an office is still held: false for an "ended" status or an end date in the past, true
     * for a "current" status, an end date still ahead, or a start with no end, and null when the
     * record gives nothing to go on. Many Wikidata-sourced offices carry no dates at all, and
     * calling those current would be a guess. OpenSanctions keeps former posts for years after
     * they end (five to fifty, by level), so this is often the most useful single fact.
     */
    Boolean isCurrent(String status, String startDate, String endDate) {
        String s = status == null ? "" : status.toLowerCase();
        if (s.contains("ended")) return false;
        LocalDate end = lastDayOf(endDate);
        if (end != null) return !end.isBefore(today);
        if (s.contains("current")) return true;
        if (startDate != null) return true;
        return null;
    }

    /** "2020" → 31 Dec 2020, "2020-05" → 31 May 2020, "2020-05-04" → that day. Null if unreadable. */
    static LocalDate lastDayOf(String partial) {
        if (partial == null) return null;
        try {
            if (partial.matches("\\d{4}-\\d{2}-\\d{2}.*")) return LocalDate.parse(partial.substring(0, 10));
            if (partial.matches("\\d{4}-\\d{2}")) {
                LocalDate first = LocalDate.parse(partial + "-01");
                return first.withDayOfMonth(first.lengthOfMonth());
            }
            if (partial.matches("\\d{4}")) return LocalDate.of(Integer.parseInt(partial), 12, 31);
        } catch (Exception ignored) {
            // fall through
        }
        return null;
    }

    /* ---------- designations ---------- */

    private List<Sanction> sanctions(JsonNode p) {
        List<Sanction> out = new ArrayList<>();
        for (JsonNode s : entities(p.path("sanctions"))) {
            JsonNode sp = s.path("properties");
            String listed = first(sp, "listingDate");
            out.add(new Sanction(
                    first(sp, "authority"), first(sp, "program"), join(values(sp, "reason")),
                    join(values(sp, "description")),
                    listed != null ? listed : first(sp, "date"),
                    first(sp, "startDate"), first(sp, "endDate"),
                    join(values(sp, "provisions")), first(sp, "status"), first(sp, "duration"),
                    values(sp, "sourceUrl").stream().map(PepDossierBuilder::safeUrl)
                            .filter(java.util.Objects::nonNull).findFirst().orElse(null),
                    reference.titlesOf(texts(s.path("datasets")))));
        }
        return out;
    }

    /* ---------- family and associates ---------- */

    /**
     * Each link names the person on the other end. On a Family or Associate entity the subject
     * sits on one side and the relative on the other, and which side depends on which inverse
     * property the link was reached through, so both are tried and the subject is skipped.
     */
    private static List<Relation> relations(JsonNode p, String selfId) {
        List<Relation> out = new ArrayList<>();
        for (String prop : List.of("familyPerson", "familyRelative", "associates", "associations")) {
            for (JsonNode link : entities(p.path(prop))) {
                JsonNode lp = link.path("properties");
                for (String side : List.of("relative", "person", "associate")) {
                    for (JsonNode other : lp.path(side)) {
                        if (!other.isObject() || selfId.equals(other.path("id").asString(""))) continue;
                        out.add(new Relation(
                                first(lp, "relationship"),
                                other.path("caption").asString(first(other.path("properties"), "name")),
                                values(other.path("properties"), "topics")));
                    }
                }
            }
        }
        return out;
    }

    /* ---------- who says so ---------- */

    /**
     * For each key fact, the values on record and the datasets asserting each, earliest sighting
     * first. Statements from the cross-reference and enrichment datasets count like any other:
     * a reviewer wants to know that Wikidata says it as much as that a parliament does.
     */
    private Map<String, List<Provenance>> provenance(JsonNode statements) {
        Map<String, Map<String, Set<String>>> datasetsByValue = new LinkedHashMap<>();
        Map<String, Map<String, String>> firstSeen = new LinkedHashMap<>();
        if (statements != null) {
            for (JsonNode s : statements) {
                String prop = s.path("prop").asString("");
                if (!PROVENANCE_PROPS.contains(prop)) continue;
                String value = s.path("value").asString(null);
                String dataset = s.path("dataset").asString(null);
                if (value == null || dataset == null) continue;
                datasetsByValue.computeIfAbsent(prop, k -> new LinkedHashMap<>())
                        .computeIfAbsent(value, k -> new LinkedHashSet<>()).add(dataset);
                String seen = s.path("first_seen").asString(null);
                if (seen != null) {
                    firstSeen.computeIfAbsent(prop, k -> new LinkedHashMap<>())
                            .merge(value, seen, (a, b) -> a.compareTo(b) <= 0 ? a : b);
                }
            }
        }
        Map<String, List<Provenance>> out = new LinkedHashMap<>();
        for (String prop : PROVENANCE_PROPS) {
            Map<String, Set<String>> byValue = datasetsByValue.get(prop);
            if (byValue == null) continue;
            List<Provenance> list = new ArrayList<>();
            byValue.forEach((value, ds) -> list.add(new Provenance(value, reference.titlesOf(ds),
                    firstSeen.getOrDefault(prop, Map.of()).get(value))));
            out.put(prop, list);
        }
        return out;
    }

    private static List<Link> links(JsonNode p, String id) {
        List<Link> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Function<String, Boolean> fresh = seen::add;
        for (String u : values(p, "wikipediaUrl")) {
            String safe = safeUrl(u);
            if (safe != null && fresh.apply(safe)) out.add(new Link("Wikipedia", safe));
        }
        for (String u : values(p, "sourceUrl")) {
            String safe = safeUrl(u);
            if (safe != null && fresh.apply(safe)) out.add(new Link("Source", safe));
            if (out.size() >= 6) break;
        }
        for (String q : values(p, "wikidataId")) {
            if (q.matches("Q\\d+")) out.add(new Link("Wikidata", "https://www.wikidata.org/wiki/" + q));
        }
        out.add(new Link("OpenSanctions", "https://www.opensanctions.org/entities/"
                + java.net.URLEncoder.encode(id, java.nio.charset.StandardCharsets.UTF_8) + "/"));
        return out;
    }

    /* ---------- reading FollowTheMoney ---------- */

    /** The plain values of a property, de-duplicated and capped. */
    static List<String> values(JsonNode props, String prop) {
        return cap(texts(props.path(prop)));
    }

    private static List<String> texts(JsonNode list) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (list.isArray()) {
            for (JsonNode v : list) {
                if (v.isValueNode() && !v.asString().isBlank()) out.add(v.asString());
            }
        }
        return new ArrayList<>(out);
    }

    /** The inline entities of a property; bare id references are skipped, having nothing to show. */
    private static List<JsonNode> entities(JsonNode list) {
        List<JsonNode> out = new ArrayList<>();
        if (list.isArray()) for (JsonNode v : list) if (v.isObject()) out.add(v);
        return out;
    }

    private static String first(JsonNode props, String prop) {
        List<String> v = texts(props.path(prop));
        return v.isEmpty() ? null : v.get(0);
    }

    /** The caption or name of the first referenced entity, or the first plain value. */
    private static String firstName(JsonNode list) {
        for (JsonNode v : list) {
            if (v.isObject()) {
                String c = v.path("caption").asString(null);
                return c != null ? c : first(v.path("properties"), "name");
            }
            if (v.isValueNode() && !v.asString().isBlank()) return v.asString();
        }
        return null;
    }

    @SafeVarargs
    private static List<String> concat(List<String>... lists) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (List<String> l : lists) out.addAll(l);
        return new ArrayList<>(out);
    }

    private static List<String> cap(List<String> list) {
        return list.size() <= LIST_CAP ? list : list.subList(0, LIST_CAP);
    }

    private static String join(List<String> list) {
        return list.isEmpty() ? null : String.join("; ", list);
    }

    /** The URL when it is absolute http(s), else null; a record's links come from third parties. */
    static String safeUrl(String url) {
        if (url == null) return null;
        try {
            URI u = URI.create(url.trim());
            String scheme = u.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) && u.getHost() != null
                    ? url.trim() : null;
        } catch (Exception e) {
            return null;
        }
    }
}
