package nz.amldock.document.ocr;

import nz.amldock.document.DocumentType;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Works out what kind of identity document a scan is from the words printed on it.
 *
 * <p>Pure and static, like {@link MrzParser}, so the rules are testable without AWS.
 *
 * <p>Covers the documents brokers actually photograph: NZ and Australian driver licences, and
 * passports when no machine-readable zone could be read (a readable MRZ classifies a passport by
 * its issuing country instead, which is stronger evidence than printed words). Anything else
 * returns null and the document keeps {@link DocumentType#UNKNOWN_ID} — an honest "not sure" is
 * worth more on an identity record than a plausible guess.
 */
public final class IdTypeClassifier {

    private IdTypeClassifier() {}

    /** NZ licences print "DRIVER LICENCE"; some AU states say "DRIVER LICENSE" or "DRIVER'S LICENCE". */
    private static final List<String> LICENCE_WORDING = List.of(
            "DRIVER LICENCE", "DRIVER LICENSE", "DRIVERS LICENCE", "DRIVERS LICENSE",
            "DRIVER'S LICENCE", "DRIVER'S LICENSE");

    /** Every Australian issuer, plus the country name some designs print instead. */
    private static final List<String> AUSTRALIAN_ISSUERS = List.of(
            "NEW SOUTH WALES", "VICTORIA", "QUEENSLAND", "SOUTH AUSTRALIA", "WESTERN AUSTRALIA",
            "TASMANIA", "NORTHERN TERRITORY", "AUSTRALIAN CAPITAL TERRITORY", "AUSTRALIA",
            "NSW", "QLD", "VIC ROADS", "VICROADS");

    /**
     * @param rawText every line OCR read off the scan, in any case and with any spacing
     * @return the specific type, or null when the text does not settle it
     */
    public static DocumentType classify(String rawText) {
        if (rawText == null || rawText.isBlank()) return null;
        String text = normalise(rawText);

        if (containsAny(text, LICENCE_WORDING)) {
            // NZ is checked first: it is the common case here, and its card prints the country
            // name in its title ("NEW ZEALAND DRIVER LICENCE").
            if (containsWord(text, "NEW ZEALAND")) return DocumentType.NZ_DRIVER_LICENCE;
            if (containsAny(text, AUSTRALIAN_ISSUERS)) return DocumentType.AU_DRIVER_LICENCE;
            return null;
        }

        if (containsWord(text, "PASSPORT")) {
            if (containsWord(text, "NEW ZEALAND")) return DocumentType.NZ_PASSPORT;
            if (containsWord(text, "AUSTRALIA")) return DocumentType.AU_PASSPORT;
            return DocumentType.OVERSEAS_PASSPORT;
        }
        return null;
    }

    /**
     * The passport type an MRZ's issuing country implies. Any readable MRZ is a passport for
     * this purpose: the deal form has no other TD3 document a broker would photograph.
     */
    public static DocumentType passportFor(String issuingCountry) {
        if ("NZL".equals(issuingCountry)) return DocumentType.NZ_PASSPORT;
        if ("AUS".equals(issuingCountry)) return DocumentType.AU_PASSPORT;
        return DocumentType.OVERSEAS_PASSPORT;
    }

    /** Uppercase, curly apostrophes straightened, all whitespace runs (newlines too) collapsed. */
    private static String normalise(String raw) {
        return raw.toUpperCase()
                .replace('’', '\'')
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static boolean containsAny(String text, List<String> phrases) {
        return phrases.stream().anyMatch(p -> containsWord(text, p));
    }

    /**
     * Whole-word match, so "NSW" is not found inside another word and "AUSTRALIA" is not found
     * inside "AUSTRALIAN".
     */
    private static boolean containsWord(String text, String phrase) {
        return Pattern.compile("(?<![A-Z])" + Pattern.quote(phrase) + "(?![A-Z])").matcher(text).find();
    }
}
