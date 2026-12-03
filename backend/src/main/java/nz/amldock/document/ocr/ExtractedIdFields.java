package nz.amldock.document.ocr;

import nz.amldock.document.DocumentType;

import java.time.LocalDate;

/**
 * What we read off one identity document.
 *
 * <p>Four fields: full name, date of birth, expiry and the document's own number — the licence
 * number on a driver licence, the passport number on a passport. Issue date is deliberately not
 * read.
 *
 * <p>{@code inferredType} is what the scan turned out to be, set only by {@link AutoIdExtractor}
 * for a document uploaded as {@link DocumentType#UNKNOWN_ID}. Null means either "the type was
 * already known" or "could not tell", and in both cases the stored type is left alone.
 *
 * <p>Any field the extractor could not determine is {@link ExtractedField#empty()} — never a
 * guess and never a placeholder. A wrong date of birth on an AML record is worse than a missing
 * one, because the missing one is visibly missing.
 */
public record ExtractedIdFields(
        ExtractedField<String> fullName,
        ExtractedField<LocalDate> dateOfBirth,
        ExtractedField<LocalDate> expiryDate,
        ExtractedField<String> idNumber,
        DocumentType inferredType,
        String rawText) {

    /** The three original fields, with no number and no inferred type. */
    public ExtractedIdFields(ExtractedField<String> fullName,
                             ExtractedField<LocalDate> dateOfBirth,
                             ExtractedField<LocalDate> expiryDate,
                             String rawText) {
        this(fullName, dateOfBirth, expiryDate, ExtractedField.empty(), null, rawText);
    }

    public ExtractedIdFields {
        if (idNumber == null) idNumber = ExtractedField.empty();
    }

    public static ExtractedIdFields empty(String rawText) {
        return new ExtractedIdFields(
                ExtractedField.empty(), ExtractedField.empty(), ExtractedField.empty(), rawText);
    }

    /** The same reading, labelled as a particular kind of document. */
    public ExtractedIdFields withInferredType(DocumentType type) {
        return new ExtractedIdFields(fullName, dateOfBirth, expiryDate, idNumber, type, rawText);
    }

    /** True when nothing at all could be read — the caller may want to try another strategy. */
    public boolean isEmpty() {
        return !fullName.isPresent() && !dateOfBirth.isPresent() && !expiryDate.isPresent()
                && !idNumber.isPresent();
    }
}
