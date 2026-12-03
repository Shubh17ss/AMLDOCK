package nz.amldock.document.ocr;

import nz.amldock.document.DocumentType;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.textract.model.Block;
import software.amazon.awssdk.services.textract.model.BlockType;
import software.amazon.awssdk.services.textract.model.Query;
import software.amazon.awssdk.services.textract.model.Relationship;
import software.amazon.awssdk.services.textract.model.RelationshipType;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reading a scan whose type is unknown, on hand-built Textract responses — the shape a queries
 * call returns: LINE blocks for every printed line, plus a QUERY block per question linked to
 * its ANSWER.
 */
class AutoIdExtractorTest {

    private final List<Block> blocks = new ArrayList<>();
    private int nextId = 0;

    private AutoIdExtractorTest line(String text) {
        blocks.add(Block.builder().id("l" + nextId++).blockType(BlockType.LINE).text(text).confidence(99f).build());
        return this;
    }

    private AutoIdExtractorTest answer(String alias, String text, float confidence) {
        String answerId = "a" + nextId++;
        blocks.add(Block.builder().id(answerId).blockType(BlockType.QUERY_RESULT).text(text).confidence(confidence).build());
        blocks.add(Block.builder().id("q" + nextId++).blockType(BlockType.QUERY)
                .query(Query.builder().alias(alias).text("?").build())
                .relationships(Relationship.builder().type(RelationshipType.ANSWER).ids(answerId).build())
                .build());
        return this;
    }

    @Test
    void anNzLicenceIsIdentifiedAndItsNumberRead() {
        line("NEW ZEALAND DRIVER LICENCE").line("1. SMITH").line("2. JANE MARY").line("5a. DL123456");
        answer(QueryIdExtractor.ALIAS_GIVEN_NAMES, "JANE MARY", 97f);
        answer(QueryIdExtractor.ALIAS_SURNAME, "SMITH", 96f);
        answer(QueryIdExtractor.ALIAS_DOB, "12-03-1985", 95f);
        answer(QueryIdExtractor.ALIAS_ID_NUMBER, "DL123456", 94f);

        ExtractedIdFields read = AutoIdExtractor.fromBlocks(blocks);

        assertThat(read.inferredType()).isEqualTo(DocumentType.NZ_DRIVER_LICENCE);
        assertThat(read.fullName().value()).isEqualTo("JANE MARY SMITH");
        assertThat(read.dateOfBirth().value()).isEqualTo(LocalDate.of(1985, 3, 12));
        assertThat(read.idNumber().value()).isEqualTo("DL123456");
    }

    @Test
    void aReadableMrzMakesItAPassportFromThatCountryWithACheckedNumber() {
        line("PASSPORT").line("SURNAME / NOM").line("ERIKSSON");
        line("P<NZLERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<");
        line("L898902C36UTO7408122F1204159ZE184226B<<<<<10");
        // A worse query reading of the number; the MRZ's must win.
        answer(QueryIdExtractor.ALIAS_PASSPORT_NO, "L898902C8", 70f);

        ExtractedIdFields read = AutoIdExtractor.fromBlocks(blocks);

        assertThat(read.inferredType()).isEqualTo(DocumentType.NZ_PASSPORT);
        assertThat(read.fullName().value()).isEqualTo("ANNA MARIA ERIKSSON");
        assertThat(read.dateOfBirth().value()).isEqualTo(LocalDate.of(1974, 8, 12));
        assertThat(read.idNumber().value()).isEqualTo("L898902C3");
        assertThat(read.idNumber().confidence()).isEqualByComparingTo("1.000");
    }

    @Test
    void anUnreadableScanComesBackEmptyAndUnclassified() {
        line("~~ glare ~~");

        ExtractedIdFields read = AutoIdExtractor.fromBlocks(blocks);

        assertThat(read.isEmpty()).isTrue();
        assertThat(read.inferredType()).isNull();
    }

    @Test
    void handlesOnlyUnknownIds() {
        AutoIdExtractor extractor = new AutoIdExtractor(null);
        assertThat(extractor.supports(DocumentType.UNKNOWN_ID)).isTrue();
        assertThat(extractor.supports(DocumentType.NZ_DRIVER_LICENCE)).isFalse();
        assertThat(extractor.supports(DocumentType.NZ_PASSPORT)).isFalse();
    }
}
