package nz.amldock.pep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;
import java.util.Map;

/**
 * Reads a /match answer into what a run keeps.
 *
 * <p><strong>A result is a match only when OpenSanctions says {@code "match": true}</strong>, that
 * is, its score is at or above the threshold we sent. /match also returns weaker candidates, so
 * "the list is not empty" would fail people who merely share a common name. Only the matches are
 * kept, and a run with any of them has FAILED.
 *
 * <p>The snapshot keeps each match's {@code explanations}: one entry per matcher feature, with the
 * feature's score, the value we sent ({@code query}), the value on the record ({@code candidate})
 * and a line of {@code detail} ("Birth years: 1965 vs 1951"). That is the answer to "why was this
 * person flagged", and it comes with the paid query, so it is kept rather than looked up again.
 * Features that never fired (score 0, nothing to say) are dropped.
 */
final class PepMatches {

    /** How many of a list property (positions, nationalities, ...) a snapshot keeps. */
    private static final int LIST_CAP = 8;

    private PepMatches() {}

    static ArrayNode matchesOf(JsonNode answer, ObjectMapper json) {
        ArrayNode out = json.createArrayNode();
        for (JsonNode r : answer.path("results")) {
            if (!r.path("match").asBoolean(false)) continue;
            ObjectNode m = out.addObject();
            m.put("id", r.path("id").asText());
            m.put("caption", r.path("caption").asText(null));
            m.put("schema", r.path("schema").asText(null));
            m.put("score", r.path("score").asDouble());
            m.set("datasets", capped(r.path("datasets"), json));
            m.put("firstSeen", r.path("first_seen").asText(null));
            m.put("lastChange", r.path("last_change").asText(null));
            JsonNode props = r.path("properties");
            m.set("topics", capped(props.path("topics"), json));
            m.set("birthDate", capped(props.path("birthDate"), json));
            m.set("country", capped(props.path("country"), json));
            m.set("nationality", capped(props.path("nationality"), json));
            m.set("position", capped(props.path("position"), json));
            m.set("explanations", explanations(r.path("explanations"), json));
        }
        return out;
    }

    /** The features that said something, in the order the matcher gave them. */
    private static ObjectNode explanations(JsonNode source, ObjectMapper json) {
        ObjectNode out = json.createObjectNode();
        if (!source.isObject()) return out;
        for (Iterator<Map.Entry<String, JsonNode>> it = source.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> f = it.next();
            JsonNode e = f.getValue();
            double score = e.path("score").asDouble(0);
            String detail = textOrNull(e.path("detail"));
            if (score == 0 && detail == null) continue;
            ObjectNode kept = out.putObject(f.getKey());
            kept.put("score", score);
            kept.put("query", textOrNull(e.path("query")));
            kept.put("candidate", textOrNull(e.path("candidate")));
            kept.put("detail", detail);
        }
        return out;
    }

    private static String textOrNull(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return null;
        String s = n.isValueNode() ? n.asText() : n.toString();
        return s.isBlank() ? null : s;
    }

    private static ArrayNode capped(JsonNode list, ObjectMapper json) {
        ArrayNode out = json.createArrayNode();
        if (!list.isArray()) return out;
        for (int i = 0; i < list.size() && i < LIST_CAP; i++) {
            JsonNode v = list.get(i);
            // Plain values only. A nested entity has no place in a summary row.
            if (v.isValueNode()) out.add(v.asText());
        }
        return out;
    }

    /** Whether any snapshot in {@code matchesJson} names this entity. */
    static boolean names(String matchesJson, String entityId, ObjectMapper json) {
        if (matchesJson == null || entityId == null) return false;
        try {
            for (JsonNode m : json.readTree(matchesJson)) {
                if (entityId.equals(m.path("id").asText())) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }
}
