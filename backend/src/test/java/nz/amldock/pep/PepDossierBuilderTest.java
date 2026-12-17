package nz.amldock.pep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.pep.dto.PepDossierDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PepDossierBuilderTest {

    /** A nested record in the shape /entities/{id}?nested=true returns for a PEP. */
    static final String ENTITY = """
            {"id":"Q1","caption":"Anna Smith","schema":"Person","datasets":["nz_parliament","wikidata"],
             "first_seen":"2023-01-01T00:00:00","last_change":"2026-11-01T00:00:00",
             "properties":{
               "name":["Anna Smith"],"alias":["A. Smith"],"birthDate":["1980-07-26"],
               "nationality":["nz"],"political":["Example Party"],"topics":["role.pep"],
               "wikidataId":["Q42"],"sourceUrl":["https://parliament.example/anna","javascript:alert(1)"],
               "positionOccupancies":[
                 {"id":"occ0","schema":"Occupancy","properties":{"post":[{"id":"pos0","schema":"Position",
                    "properties":{"name":["Party leader"]}}]}},
                 {"id":"occ1","schema":"Occupancy","datasets":["nz_parliament"],"properties":{
                    "holder":["Q1"],"startDate":["2014"],"endDate":["2020-10-17"],"status":["ended"],
                    "post":[{"id":"pos1","schema":"Position","caption":"Member of Parliament",
                             "properties":{"name":["Member of Parliament"],"country":["nz"]}}]}},
                 {"id":"occ2","schema":"Occupancy","datasets":["nz_parliament","wikidata"],"properties":{
                    "holder":["Q1"],"startDate":["2023-11-27"],
                    "post":[{"id":"pos2","schema":"Position","properties":{"name":["Minister of Finance"],"country":["nz"]}}]}}],
               "sanctions":[
                 {"id":"s1","schema":"Sanction","properties":{
                    "authority":["Example Authority"],"program":["EX-1"],"reason":["Testing"],
                    "listingDate":["2022-03-01"],"sourceUrl":["https://sanctions.example/1"]}},
                 {"id":"s2","schema":"Sanction","properties":{
                    "authority":["Exchange"],"date":["2018-05-07"],"description":["Order particulars"],
                    "duration":["REVOKED ON 19.08.2020"],"endDate":["2020-08-19"]}}],
               "familyPerson":[
                 {"id":"f1","schema":"Family","properties":{"person":["Q1"],"relationship":["spouse"],
                    "relative":[{"id":"Q2","caption":"Ben Smith","properties":{"topics":["role.rca"]}}]}}]
             }}
            """;

    static final String STATEMENTS = """
            [
             {"prop":"position","value":"Minister of Finance","dataset":"nz_parliament","first_seen":"2023-12-01T00:00:00"},
             {"prop":"position","value":"Minister of Finance","dataset":"wikidata","first_seen":"2023-11-30T00:00:00"},
             {"prop":"birthDate","value":"1980-07-26","dataset":"wikidata","first_seen":"2023-01-01T00:00:00"},
             {"prop":"name","value":"Anna Smith","dataset":"wikidata","first_seen":"2023-01-01T00:00:00"}
            ]
            """;

    @Mock PepReferenceData reference;
    final ObjectMapper json = new ObjectMapper();

    PepDossierDto build() throws Exception {
        Map<String, PepReferenceData.DatasetInfo> titles = Map.of(
                "nz_parliament", new PepReferenceData.DatasetInfo("nz_parliament", "NZ Parliament Members", "Members.", "NZ Parliament", "https://parliament.example"),
                "wikidata", new PepReferenceData.DatasetInfo("wikidata", "Wikidata", null, null, null));
        when(reference.dataset(anyString())).thenAnswer(inv -> titles.getOrDefault(inv.getArgument(0),
                new PepReferenceData.DatasetInfo(inv.getArgument(0), null, null, null, null)));
        when(reference.titlesOf(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            java.util.List<String> out = new java.util.ArrayList<>();
            for (Object n : (Iterable<?>) inv.getArgument(0)) out.add(titles.containsKey(n) ? titles.get(n).title() : (String) n);
            return out;
        });
        JsonNode entity = json.readTree(ENTITY);
        return new PepDossierBuilder(reference, LocalDate.of(2026, 12, 17)).build(entity, json.readTree(STATEMENTS));
    }

    @Test
    void positionsAreListedServingFirstWithTheirDates() throws Exception {
        var positions = build().positions();

        assertThat(positions).extracting(PepDossierDto.Position::title)
                .containsExactly("Minister of Finance", "Party leader", "Member of Parliament");
        assertThat(positions.get(0).current()).isTrue();
        assertThat(positions.get(0).startDate()).isEqualTo("2023-11-27");
        assertThat(positions.get(0).sources()).containsExactly("NZ Parliament Members", "Wikidata");
        // Undated: the record does not say, so neither does the dossier.
        assertThat(positions.get(1).current()).isNull();
        assertThat(positions.get(2).current()).isFalse();
        assertThat(positions.get(2).endDate()).isEqualTo("2020-10-17");
        assertThat(positions.get(2).countries()).containsExactly("nz");
    }

    @Test
    void sanctionsAndRelationsAreExtracted() throws Exception {
        PepDossierDto d = build();

        assertThat(d.sanctions()).hasSize(2);
        assertThat(d.sanctions().get(0)).satisfies(s -> {
            assertThat(s.authority()).isEqualTo("Example Authority");
            assertThat(s.reason()).isEqualTo("Testing");
            assertThat(s.listingDate()).isEqualTo("2022-03-01");
        });
        // No listingDate: the record's own date stands in, with the source's account and duration.
        assertThat(d.sanctions().get(1)).satisfies(s -> {
            assertThat(s.listingDate()).isEqualTo("2018-05-07");
            assertThat(s.description()).isEqualTo("Order particulars");
            assertThat(s.duration()).isEqualTo("REVOKED ON 19.08.2020");
        });
        assertThat(d.relations()).singleElement().satisfies(r -> {
            assertThat(r.relationship()).isEqualTo("spouse");
            assertThat(r.name()).isEqualTo("Ben Smith");
        });
    }

    @Test
    void provenanceNamesTheDatasetsBehindEachKeyFact() throws Exception {
        var provenance = build().provenance();

        // Positions carry their own sources; provenance covers the person's own facts.
        assertThat(provenance).containsOnlyKeys("birthDate");
        assertThat(provenance.get("birthDate")).singleElement().satisfies(p -> {
            assertThat(p.value()).isEqualTo("1980-07-26");
            assertThat(p.sources()).containsExactly("Wikidata");
            assertThat(p.firstSeen()).isEqualTo("2023-01-01T00:00:00");
        });
    }

    @Test
    void sourcesAreTitledAndUnsafeLinksDropped() throws Exception {
        PepDossierDto d = build();

        assertThat(d.sources()).extracting(PepDossierDto.Source::title).containsExactly("NZ Parliament Members", "Wikidata");
        assertThat(d.links()).extracting(PepDossierDto.Link::url)
                .contains("https://parliament.example/anna", "https://www.wikidata.org/wiki/Q42")
                .noneMatch(u -> u.startsWith("javascript"));
        assertThat(d.identity().political()).containsExactly("Example Party");
    }

    @Test
    void endDatesAreReadToTheEndOfTheirPeriod() {
        var b = new PepDossierBuilder(reference, LocalDate.of(2026, 12, 17));
        assertThat(b.isCurrent(null, null, "2026")).isTrue();
        assertThat(b.isCurrent(null, null, "2026-11")).isFalse();
        assertThat(b.isCurrent(null, "2020", null)).isTrue();
        assertThat(b.isCurrent("current", null, null)).isTrue();
        assertThat(b.isCurrent(null, null, null)).isNull();
        assertThat(b.isCurrent("ended", "2020", null)).isFalse();
    }
}
