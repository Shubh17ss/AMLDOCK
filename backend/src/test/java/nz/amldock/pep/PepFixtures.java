package nz.amldock.pep;

import nz.amldock.beneficialowner.BeneficialOwner;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipNode;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.LocalDate;

final class PepFixtures {

    static final LocalDate DOB = LocalDate.of(1980, 7, 26);

    private PepFixtures() {}

    static PepSettings settings(boolean enabled) {
        return settings(enabled, "http://localhost:1");
    }

    static PepSettings settings(boolean enabled, String baseUrl) {
        return new PepSettings(enabled, baseUrl, "test-key", "default", "logic-v2", 0.7, 5,
                Duration.ofHours(24), Duration.ofDays(7), 3, Duration.ofMinutes(5),
                Duration.ofSeconds(2), Duration.ofSeconds(5), 15);
    }

    static OwnershipNode individual(Long id, String name, LocalDate dob) {
        OwnershipNode n = new OwnershipNode();
        ReflectionTestUtils.setField(n, "id", id);
        n.setNodeType(NodeType.INDIVIDUAL);
        n.setDisplayName(name);
        n.setDateOfBirth(dob);
        n.setOwnershipStructureId(30L);
        n.setBeneficialOwnerId(900L);
        return n;
    }

    static BeneficialOwner person(String country) {
        BeneficialOwner p = new BeneficialOwner();
        ReflectionTestUtils.setField(p, "id", 900L);
        p.setCountryOfResidence(country);
        return p;
    }

    static PepCheck check(Long id, String name, LocalDate dob, String country, PepCheckStatus status) {
        PepCheck c = new PepCheck();
        ReflectionTestUtils.setField(c, "id", id);
        c.setOwnershipNodeId(10L);
        c.setDealId(1L);
        c.setQueryName(name);
        c.setQueryDob(dob);
        c.setQueryCountry(country);
        c.setStatus(status);
        c.setTrigger(PepTrigger.AUTO);
        return c;
    }
}
