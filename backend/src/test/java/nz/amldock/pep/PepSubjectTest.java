package nz.amldock.pep;

import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipNode;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static nz.amldock.pep.PepFixtures.DOB;
import static nz.amldock.pep.PepFixtures.individual;
import static nz.amldock.pep.PepFixtures.person;
import static nz.amldock.pep.PepFixtures.settings;
import static org.assertj.core.api.Assertions.assertThat;

class PepSubjectTest {

    @Test
    void anIndividualWithAllThreeDetailsIsScreenable() {
        assertThat(PepSubject.of(individual(10L, "Anna Smith", DOB), person("nz")))
                .hasValueSatisfying(s -> {
                    assertThat(s.name()).isEqualTo("Anna Smith");
                    assertThat(s.country()).isEqualTo("NZ");
                });
    }

    @Test
    void eachMissingDetailIsNamed() {
        OwnershipNode n = individual(10L, " ", null);
        assertThat(PepSubject.of(n, person(null))).isEmpty();
        assertThat(PepSubject.missingFor(n, person(null)))
                .containsExactly("name", "dateOfBirth", "countryOfResidence");
        assertThat(PepSubject.missingFor(individual(10L, "Anna", DOB), null)).containsExactly("countryOfResidence");
    }

    @Test
    void theDateOfBirthFallsBackToThePersonRecord() {
        var p = person("NZ");
        p.setDateOfBirth(DOB);
        assertThat(PepSubject.of(individual(10L, "Anna Smith", null), p))
                .hasValueSatisfying(s -> assertThat(s.dob()).isEqualTo(DOB));
    }

    @Test
    void entitiesAreNeverScreened() {
        OwnershipNode n = individual(10L, "Acme Ltd", DOB);
        n.setNodeType(NodeType.PRIVATE_COMPANY);
        assertThat(PepSubject.of(n, person("NZ"))).isEmpty();
    }

    @Test
    void namesCompareIgnoringCaseAndSpacing() {
        PepSubject a = new PepSubject("ANNA   Smith ", DOB, "nz");
        PepSubject b = new PepSubject("anna smith", DOB, "NZ");
        assertThat(a.sameAs(b)).isTrue();
        assertThat(a.cacheKey(settings(true))).isEqualTo(b.cacheKey(settings(true)));
    }

    @Test
    void anyChangedDetailIsADifferentQuestion() {
        PepSubject a = new PepSubject("Anna Smith", DOB, "NZ");
        assertThat(a.sameAs(new PepSubject("Anna Smyth", DOB, "NZ"))).isFalse();
        assertThat(a.sameAs(new PepSubject("Anna Smith", LocalDate.of(1980, 7, 27), "NZ"))).isFalse();
        assertThat(a.sameAs(new PepSubject("Anna Smith", DOB, "AU"))).isFalse();
        assertThat(a.cacheKey(settings(true)))
                .isNotEqualTo(new PepSubject("Anna Smith", DOB, "AU").cacheKey(settings(true)));
    }
}
