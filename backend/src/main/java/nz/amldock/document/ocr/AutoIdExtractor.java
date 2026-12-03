package nz.amldock.document.ocr;

import nz.amldock.document.DocumentType;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.textract.model.Block;
import software.amazon.awssdk.services.textract.model.BlockType;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Reads an ID whose kind is unknown, and says what kind it turned out to be.
 *
 * <p>The deal form uploads every scan as {@link DocumentType#UNKNOWN_ID}; this is the extractor
 * for that type. It makes <strong>one</strong> Textract call, the same queries call the licence
 * path uses, because that response carries the page's LINE blocks as well as the answers. The
 * MRZ can be searched for among those lines without a second, text-only call.
 *
 * <ol>
 *   <li>A readable MRZ means a passport. Its issuing country picks NZ, AU or overseas, and its
 *       check-digited dates and number win over the query answers. Query answers fill only the
 *       gaps the MRZ left — a name line too smudged to parse, say.</li>
 *   <li>Otherwise the query answers stand, and {@link IdTypeClassifier} reads the printed words
 *       for "NEW ZEALAND DRIVER LICENCE" and the like.</li>
 * </ol>
 *
 * <p>A type that cannot be settled is returned as null, and the document keeps
 * {@code UNKNOWN_ID}. Nothing here throws for an unreadable scan: the individual already exists
 * (created on upload), and an empty reading simply leaves them as the scan's filename.
 */
@Component
public class AutoIdExtractor implements IdExtractor {

    private final QueryIdExtractor queries;

    public AutoIdExtractor(QueryIdExtractor queries) {
        this.queries = queries;
    }

    @Override
    public boolean supports(DocumentType type) {
        return type.extraction() == DocumentType.Extraction.AUTO;
    }

    @Override
    public ExtractedIdFields extract(String bucket, String s3Key) {
        return fromBlocks(queries.analyze(bucket, s3Key));
    }

    /** Everything after the Textract call. Pure, so it is testable on hand-built blocks. */
    static ExtractedIdFields fromBlocks(List<Block> blocks) {
        ExtractedIdFields asked = QueryIdExtractor.fieldsFrom(blocks);

        List<Block> lines = blocks.stream()
                .filter(b -> b.blockType() == BlockType.LINE && b.text() != null)
                .toList();
        Optional<MrzParser.Mrz> mrz = MrzParser.parse(lines.stream().map(Block::text).toList());

        if (mrz.isPresent()) {
            String rawText = lines.stream().map(Block::text).collect(Collectors.joining("\n"));
            ExtractedIdFields read = PassportMrzExtractor.fromMrz(mrz.get(), lines, rawText);
            return new ExtractedIdFields(
                    either(read.fullName(), asked.fullName()),
                    either(read.dateOfBirth(), asked.dateOfBirth()),
                    either(read.expiryDate(), asked.expiryDate()),
                    either(read.idNumber(), asked.idNumber()),
                    IdTypeClassifier.passportFor(mrz.get().issuingCountry()),
                    rawText);
        }

        return asked.withInferredType(IdTypeClassifier.classify(asked.rawText()));
    }

    private static <T> ExtractedField<T> either(ExtractedField<T> preferred, ExtractedField<T> fallback) {
        return preferred.isPresent() ? preferred : fallback;
    }
}
