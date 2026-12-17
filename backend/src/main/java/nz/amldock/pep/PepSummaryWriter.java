package nz.amldock.pep;

import nz.amldock.pep.dto.PepDossierDto.Position;
import nz.amldock.pep.dto.PepDossierDto.Relation;
import nz.amldock.pep.dto.PepDossierDto.Sanction;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Says, in a few plain sentences, why a record is on a watchlist: what it is listed as, the offices
 * held, who listed or sanctioned it and for what, and where that comes from.
 *
 * <p>Written for a reviewer who does not know how screening works. Nothing here mentions how the
 * record was matched (no scores, no feature names); that belongs to the matcher, not the reader.
 */
final class PepSummaryWriter {

    private static final int MAX_POSITIONS = 3;
    private static final int MAX_LISTINGS = 3;
    private static final int MAX_RELATIONS = 2;
    private static final int MAX_SOURCES = 4;
    private static final int NOTE_CHARS = 400;

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

    /**
     * What each topic means, worded to follow "{name} is". Ordered by weight, so the most serious
     * reason a record is listed comes first. Topics not here are left out rather than shown as codes.
     */
    private static final Map<String, String> TOPIC_PHRASES = new LinkedHashMap<>();

    static {
        TOPIC_PHRASES.put("sanction", "under sanctions");
        TOPIC_PHRASES.put("crime.terror", "linked to terrorism");
        TOPIC_PHRASES.put("crime.war", "linked to war crimes");
        TOPIC_PHRASES.put("wanted", "wanted by law enforcement");
        TOPIC_PHRASES.put("sanction.linked", "linked to a sanctioned person or organisation");
        TOPIC_PHRASES.put("sanction.counter", "subject to counter-sanctions");
        TOPIC_PHRASES.put("crime.fin", "linked to financial crime");
        TOPIC_PHRASES.put("crime.fraud", "linked to fraud");
        TOPIC_PHRASES.put("crime.cyber", "linked to cybercrime");
        TOPIC_PHRASES.put("crime.traffick", "linked to trafficking");
        TOPIC_PHRASES.put("crime.boss", "linked to organised crime");
        TOPIC_PHRASES.put("crime.theft", "linked to theft");
        TOPIC_PHRASES.put("crime", "linked to criminal activity");
        TOPIC_PHRASES.put("debarment", "debarred (barred from contracts, markets or public funding)");
        TOPIC_PHRASES.put("reg.action", "subject to regulatory enforcement action");
        TOPIC_PHRASES.put("reg.warn", "named in a regulatory warning or enforcement action");
        TOPIC_PHRASES.put("export.control", "subject to export controls");
        TOPIC_PHRASES.put("corp.disqual", "disqualified from acting as a company director");
        TOPIC_PHRASES.put("role.pep", "a politically exposed person (holds or has held a prominent public office)");
        TOPIC_PHRASES.put("role.rca", "a relative or close associate of a politically exposed person");
        TOPIC_PHRASES.put("role.oligarch", "described as an oligarch");
        TOPIC_PHRASES.put("poi", "a person of interest to the authorities");
    }

    private final LocalDate today;

    PepSummaryWriter(LocalDate today) {
        this.today = today;
    }

    List<String> write(String caption, String schema, List<String> topics, List<Position> positions,
                       List<Sanction> sanctions, List<Relation> relations, List<String> notes,
                       List<String> sourceTitles) {
        String name = caption == null || caption.isBlank() ? "This record" : caption;
        List<String> out = new ArrayList<>();

        out.add(whyListed(name, topics));
        positions(positions).forEach(out::add);
        listings(sanctions, topics).forEach(out::add);
        if (topics.contains("role.rca")) {
            String links = relationsSentence(relations);
            if (links != null) out.add(links);
        }
        String kind = recordKind(schema);
        if (kind != null) out.add(kind);
        String note = note(notes);
        if (note != null) out.add(note);
        if (!sourceTitles.isEmpty()) out.add(sources(sourceTitles));
        return out;
    }

    /* ---------- the sentences ---------- */

    private static String whyListed(String name, List<String> topics) {
        Set<String> phrases = new LinkedHashSet<>();
        for (Map.Entry<String, String> t : TOPIC_PHRASES.entrySet()) {
            if (topics.contains(t.getKey())) phrases.add(t.getValue());
        }
        // Any crime.* sub-topic not worded above still reads as criminal activity.
        if (topics.stream().anyMatch(t -> t.startsWith("crime.") && !TOPIC_PHRASES.containsKey(t))) {
            phrases.add(TOPIC_PHRASES.get("crime"));
        }
        if (phrases.isEmpty()) return name + " appears on a watchlist.";
        return name + " is " + joinWords(new ArrayList<>(phrases)) + ".";
    }

    private List<String> positions(List<Position> positions) {
        List<String> out = new ArrayList<>();
        int shown = 0;
        for (Position p : positions) {
            if (p.title() == null) continue;
            if (shown == MAX_POSITIONS) break;
            String where = countries(p.countries());
            String post = p.title() + (where == null ? "" : " (" + where + ")");
            if (Boolean.TRUE.equals(p.current())) {
                out.add("Currently " + post + (p.startDate() == null ? "" : ", since " + date(p.startDate())) + ".");
            } else if (Boolean.FALSE.equals(p.current())) {
                String span = p.startDate() != null && p.endDate() != null
                        ? ", " + date(p.startDate()) + " to " + date(p.endDate())
                        : p.endDate() != null ? ", until " + date(p.endDate()) : "";
                out.add("Formerly " + post + span + ".");
            } else {
                out.add("Has held the post of " + post + ".");
            }
            shown++;
        }
        long more = positions.stream().filter(p -> p.title() != null).count() - shown;
        if (more > 0) out.add("They have held " + more + " other position" + (more == 1 ? "" : "s") + ".");
        return out;
    }

    private List<String> listings(List<Sanction> sanctions, List<String> topics) {
        List<String> out = new ArrayList<>();
        String verb = topics.contains("sanction") ? "sanctioned"
                : topics.contains("debarment") ? "debarred"
                : topics.contains("reg.warn") || topics.contains("reg.action") ? "took action against"
                : "listed";
        int shown = 0;
        for (Sanction s : sanctions) {
            if (shown == MAX_LISTINGS) break;
            StringBuilder sb = new StringBuilder();
            sb.append(s.authority() != null ? s.authority() : "An authority").append(' ').append(verb).append(" them");
            if (s.listingDate() != null) sb.append(" on ").append(date(s.listingDate()));
            if (s.program() != null) sb.append(" under ").append(s.program());
            String why = s.reason() != null ? s.reason() : s.description();
            String quoted = why == null ? null : trimTo(why, NOTE_CHARS);
            if (quoted != null) sb.append(": “").append(quoted).append('”');
            // A quote that already ends its sentence needs no second full stop after it.
            if (quoted == null || !quoted.matches(".*[.!?…]$")) sb.append('.');
            String ended = ending(s);
            if (ended != null) sb.append(' ').append(ended);
            out.add(sb.toString());
            shown++;
        }
        int more = sanctions.size() - shown;
        if (more > 0) out.add("They appear on " + more + " more list" + (more == 1 ? "" : "s") + ".");
        return out;
    }

    /** Whether, and how, a listing has ended, e.g. "This was revoked on 19 Aug 2020." */
    private String ending(Sanction s) {
        boolean revoked = s.duration() != null && s.duration().toLowerCase(Locale.ROOT).contains("revok");
        LocalDate end = PepDossierBuilder.lastDayOf(s.endDate());
        if (end != null) {
            if (end.isBefore(today)) return "This was " + (revoked ? "revoked" : "lifted") + " on " + date(s.endDate()) + ".";
            return "It runs until " + date(s.endDate()) + ".";
        }
        // Only in a script the reader can be assumed to read; some lists give it in their own language.
        if (s.duration() != null && s.duration().matches(".*[A-Za-z].*")) {
            return "Duration: " + sentenceCase(s.duration()) + ".";
        }
        return null;
    }

    private static String relationsSentence(List<Relation> relations) {
        List<String> parts = new ArrayList<>();
        for (Relation r : relations) {
            if (r.name() == null) continue;
            if (parts.size() == MAX_RELATIONS) break;
            parts.add(r.name() + (r.relationship() == null ? "" : " (" + r.relationship() + ")"));
        }
        return parts.isEmpty() ? null : "This is because of their link to " + joinWords(parts) + ".";
    }

    private static String recordKind(String schema) {
        if (schema == null || "Person".equals(schema)) return null;
        if ("LegalEntity".equals(schema)) return "The record does not say whether this is a person or an organisation.";
        if (List.of("Company", "Organization", "PublicBody").contains(schema)) {
            return "This record is for an organisation, not a person.";
        }
        return null;
    }

    private static String note(List<String> notes) {
        if (notes == null || notes.isEmpty()) return null;
        String n = notes.get(0).trim().replaceAll("\\s+", " ");
        return n.isEmpty() ? null : "The source notes: “" + trimTo(n, NOTE_CHARS) + "”";
    }

    private static String sources(List<String> titles) {
        List<String> shown = titles.subList(0, Math.min(MAX_SOURCES, titles.size()));
        int more = titles.size() - shown.size();
        return "Source" + (titles.size() == 1 ? "" : "s") + ": " + String.join(", ", shown)
                + (more > 0 ? " and " + more + " more" : "") + ".";
    }

    /* ---------- wording helpers ---------- */

    /** "2018-05-07" → "7 May 2018", "2020-05" → "May 2020", anything else as given. */
    static String date(String partial) {
        if (partial == null) return null;
        try {
            if (partial.matches("\\d{4}-\\d{2}-\\d{2}.*")) return LocalDate.parse(partial.substring(0, 10)).format(DAY);
            if (partial.matches("\\d{4}-\\d{2}")) return YearMonth.parse(partial).format(MONTH);
        } catch (Exception ignored) {
            // fall through
        }
        return partial;
    }

    /** Country codes as English names: "nz" → "New Zealand". Unknown codes stay as given. */
    static String countries(List<String> codes) {
        if (codes == null || codes.isEmpty()) return null;
        Set<String> names = new LinkedHashSet<>();
        for (String c : codes) {
            String code = c.trim().toUpperCase(Locale.ROOT);
            String name = code.length() == 2 ? Locale.of("", code).getDisplayCountry(Locale.ENGLISH) : "";
            names.add(name.isBlank() || name.equalsIgnoreCase(code) ? c : name);
        }
        return String.join(", ", names);
    }

    static String joinWords(List<String> words) {
        if (words.size() == 1) return words.get(0);
        return String.join(", ", words.subList(0, words.size() - 1)) + " and " + words.get(words.size() - 1);
    }

    /** Cut at a word boundary, with an ellipsis, so a long note does not swamp the summary. */
    private static String trimTo(String s, int max) {
        String t = s.trim().replaceAll("\\s+", " ");
        if (t.length() <= max) return t;
        int cut = t.lastIndexOf(' ', max);
        return t.substring(0, cut > max / 2 ? cut : max) + "…";
    }

    /** "REVOKED ON 19.08.2020" → "Revoked on 19.08.2020"; text already in mixed case is left alone. */
    private static String sentenceCase(String s) {
        String t = s.trim();
        if (!t.equals(t.toUpperCase(Locale.ROOT))) return t;
        String lower = t.toLowerCase(Locale.ROOT);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }
}
