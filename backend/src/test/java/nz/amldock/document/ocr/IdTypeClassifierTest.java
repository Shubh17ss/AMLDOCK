package nz.amldock.document.ocr;

import nz.amldock.document.DocumentType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Working out what an ID is from the words printed on it. Pure, so no mocks. */
class IdTypeClassifierTest {

    @Test
    void recognisesAnNzDriverLicence() {
        String front = """
                NEW ZEALAND DRIVER LICENCE
                1. SMITH
                2. JANE MARY
                3. 12-03-1985
                5a. DL123456  5b. 387
                """;
        assertThat(IdTypeClassifier.classify(front)).isEqualTo(DocumentType.NZ_DRIVER_LICENCE);
    }

    @Test
    void toleratesOcrSplittingTheTitleAcrossLines() {
        assertThat(IdTypeClassifier.classify("new zealand\ndriver   licence"))
                .isEqualTo(DocumentType.NZ_DRIVER_LICENCE);
    }

    @Test
    void recognisesAnAustralianStateLicence() {
        assertThat(IdTypeClassifier.classify("NEW SOUTH WALES\nDRIVER LICENCE\nCARD NUMBER 2012345678"))
                .isEqualTo(DocumentType.AU_DRIVER_LICENCE);
        assertThat(IdTypeClassifier.classify("Victoria Australia\nDriver Licence"))
                .isEqualTo(DocumentType.AU_DRIVER_LICENCE);
        assertThat(IdTypeClassifier.classify("QLD\nDRIVER'S LICENCE"))
                .isEqualTo(DocumentType.AU_DRIVER_LICENCE);
    }

    @Test
    void leavesALicenceFromNeitherCountryUnclassified() {
        assertThat(IdTypeClassifier.classify("DRIVER LICENSE\nSTATE OF CALIFORNIA")).isNull();
    }

    @Test
    void recognisesPassportsByCountryWhenNoMrzWasRead() {
        assertThat(IdTypeClassifier.classify("NEW ZEALAND PASSPORT")).isEqualTo(DocumentType.NZ_PASSPORT);
        assertThat(IdTypeClassifier.classify("AUSTRALIA\nPASSPORT")).isEqualTo(DocumentType.AU_PASSPORT);
        assertThat(IdTypeClassifier.classify("PASSPORT\nREPUBLIC OF INDIA")).isEqualTo(DocumentType.OVERSEAS_PASSPORT);
    }

    @Test
    void doesNotMatchAWordInsideAnotherWord() {
        // "AUSTRALIAN" is not "AUSTRALIA"; "PASSPORTS" in prose on a card is not a passport.
        assertThat(IdTypeClassifier.classify("DRIVER LICENCE\nAUSTRALIANS ABROAD")).isNull();
    }

    @Test
    void leavesAnythingElseUnclassified() {
        assertThat(IdTypeClassifier.classify("COUNTDOWN ONECARD")).isNull();
        assertThat(IdTypeClassifier.classify("")).isNull();
        assertThat(IdTypeClassifier.classify(null)).isNull();
    }

    @Test
    void mapsMrzCountriesToPassportTypes() {
        assertThat(IdTypeClassifier.passportFor("NZL")).isEqualTo(DocumentType.NZ_PASSPORT);
        assertThat(IdTypeClassifier.passportFor("AUS")).isEqualTo(DocumentType.AU_PASSPORT);
        assertThat(IdTypeClassifier.passportFor("GBR")).isEqualTo(DocumentType.OVERSEAS_PASSPORT);
        assertThat(IdTypeClassifier.passportFor(null)).isEqualTo(DocumentType.OVERSEAS_PASSPORT);
    }
}
