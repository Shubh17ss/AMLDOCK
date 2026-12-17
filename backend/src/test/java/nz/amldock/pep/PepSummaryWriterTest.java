package nz.amldock.pep;

import nz.amldock.pep.dto.PepDossierDto.Position;
import nz.amldock.pep.dto.PepDossierDto.Relation;
import nz.amldock.pep.dto.PepDossierDto.Sanction;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PepSummaryWriterTest {

    final PepSummaryWriter writer = new PepSummaryWriter(LocalDate.of(2026, 12, 17));

    static Sanction listing(String authority, String program, String reason, String description,
                            String date, String end, String duration) {
        return new Sanction(authority, program, reason, description, date, null, end, null, null, duration, null, List.of());
    }

    static Position position(String title, String start, String end, Boolean current) {
        return new Position(title, null, List.of("nz"), null, start, end, null, null, null, current, List.of());
    }

    /** The record behind the first real failed check: an NSE India debarment, since revoked. */
    @Test
    void aRevokedRegulatoryDebarmentReadsPlainly() {
        List<String> summary = writer.write("Harshad C Mehta", "LegalEntity", List.of("reg.warn"), List.of(),
                List.of(listing("National Stock Exchange of India Limited", null, null,
                        "Order Particulars: Exclusively listed companies of De-recognized/Non-operational/exited "
                                + "Stock Exchanges placed in the Dissemination Board (DB).",
                        "2018-05-07", "2020-08-19", "REVOKED ON 19.08.2020")),
                List.of(), List.of(), List.of("NSE Debarred Entities"));

        assertThat(summary).containsExactly(
                "Harshad C Mehta is named in a regulatory warning or enforcement action.",
                "National Stock Exchange of India Limited took action against them on 7 May 2018: "
                        + "“Order Particulars: Exclusively listed companies of De-recognized/Non-operational/exited "
                        + "Stock Exchanges placed in the Dissemination Board (DB).” This was revoked on 19 Aug 2020.",
                "The record does not say whether this is a person or an organisation.",
                "Source: NSE Debarred Entities.");
    }

    @Test
    void aSittingMinisterReadsAsAPepWithTheirOffices() {
        List<String> summary = writer.write("Anna Smith", "Person", List.of("role.pep"),
                List.of(position("Minister of Finance", "2023-11-27", null, true),
                        position("Member of Parliament", "2014", "2020-10-17", false),
                        position("Party leader", null, null, null)),
                List.of(), List.of(), List.of(), List.of("NZ Parliament Members", "Wikidata"));

        assertThat(summary).containsExactly(
                "Anna Smith is a politically exposed person (holds or has held a prominent public office).",
                "Currently Minister of Finance (New Zealand), since 27 Nov 2023.",
                "Formerly Member of Parliament (New Zealand), 2014 to 17 Oct 2020.",
                "Has held the post of Party leader (New Zealand).",
                "Sources: NZ Parliament Members, Wikidata.");
    }

    @Test
    void manyListingsAreCappedWithACount() {
        List<Sanction> sanctions = new ArrayList<>();
        for (int i = 1; i <= 5; i++) sanctions.add(listing("Authority " + i, "Program " + i, "Reason " + i, null, "2022-03-0" + i, null, null));

        List<String> summary = writer.write("Ivan Example", "Person", List.of("sanction", "role.pep"), List.of(),
                sanctions, List.of(), List.of(), List.of());

        assertThat(summary.get(0)).isEqualTo("Ivan Example is under sanctions and a politically exposed person "
                + "(holds or has held a prominent public office).");
        assertThat(summary).contains("Authority 1 sanctioned them on 1 Mar 2022 under Program 1: “Reason 1”.")
                .contains("They appear on 2 more lists.")
                .doesNotContain("Authority 4 sanctioned them on 4 Mar 2022 under Program 4: “Reason 4”.");
    }

    @Test
    void aRelativeIsExplainedThroughTheirLink() {
        List<String> summary = writer.write("Ben Smith", "Person", List.of("role.rca"), List.of(), List.of(),
                List.of(new Relation("spouse", "Anna Smith", List.of("role.pep"))), List.of(), List.of());

        assertThat(summary).containsExactly(
                "Ben Smith is a relative or close associate of a politically exposed person.",
                "This is because of their link to Anna Smith (spouse).");
    }

    @Test
    void unknownTopicsFallBackToAWatchlistAndLongNotesAreCut() {
        String longNote = "word ".repeat(200);
        List<String> summary = writer.write(null, "Person", List.of("something.new"), List.of(), List.of(), List.of(),
                List.of(longNote), List.of());

        assertThat(summary.get(0)).isEqualTo("This record appears on a watchlist.");
        assertThat(summary.get(1)).startsWith("The source notes: “word word").endsWith("…”").hasSizeLessThan(440);
    }

    @Test
    void theSummaryNeverUsesMatcherVocabulary() {
        List<String> summary = writer.write("Anna Smith", "LegalEntity", List.of("role.pep", "sanction", "crime.fin", "reg.warn"),
                List.of(position("Minister", "2020", null, true)),
                List.of(listing("Authority", "P", "R", null, "2022-01-01", null, null)),
                List.of(), List.of("A note"), List.of("Source A"));

        assertThat(String.join(" ", summary).toLowerCase())
                .doesNotContain("score").doesNotContain("vessel").doesNotContain("symbol").doesNotContain("feature")
                .doesNotContain("match");
    }
}
