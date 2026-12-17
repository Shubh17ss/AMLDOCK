package nz.amldock.pep;

import nz.amldock.beneficialowner.BeneficialOwner;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Who a screen asks about: the three details OpenSanctions is given. A screen runs only when all
 * three are known, and runs again only when one of them changes.
 *
 * @param name    as the owner is named, trimmed and with runs of whitespace collapsed
 * @param dob     date of birth
 * @param country ISO 3166 alpha-2 country of residence, upper case
 */
public record PepSubject(String name, LocalDate dob, String country) {

    public PepSubject {
        name = tidy(name);
        country = country == null ? null : country.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * The subject an owner currently presents, or empty if they are not an individual or one of the
     * three details is missing.
     *
     * <p>The date of birth is the node's, falling back to the person's, the same rule the
     * individuals register reads by. Country of residence lives only on the person.
     */
    public static Optional<PepSubject> of(OwnershipNode node, BeneficialOwner person) {
        if (node == null || node.getNodeType() != NodeType.INDIVIDUAL) return Optional.empty();
        PepSubject s = new PepSubject(node.getDisplayName(), dobOf(node, person),
                person == null ? null : person.getCountryOfResidence());
        return s.missing().isEmpty() ? Optional.of(s) : Optional.empty();
    }

    /** The details an individual still needs before they can be screened, by form field name. */
    public static List<String> missingFor(OwnershipNode node, BeneficialOwner person) {
        return new PepSubject(node.getDisplayName(), dobOf(node, person),
                person == null ? null : person.getCountryOfResidence()).missing();
    }

    private static LocalDate dobOf(OwnershipNode node, BeneficialOwner person) {
        if (node.getDateOfBirth() != null) return node.getDateOfBirth();
        return person == null ? null : person.getDateOfBirth();
    }

    public List<String> missing() {
        List<String> out = new ArrayList<>(3);
        if (name == null || name.isEmpty()) out.add("name");
        if (dob == null) out.add("dateOfBirth");
        if (country == null || country.isEmpty()) out.add("countryOfResidence");
        return out;
    }

    /**
     * Whether two subjects are the same question. Names compare after Unicode compatibility folding
     * and case folding, so "ANNA  Smith" and "Anna Smith" are one person to the cache and to the
     * change detection, as they are to OpenSanctions.
     */
    public boolean sameAs(PepSubject other) {
        return other != null
                && foldedName().equals(other.foldedName())
                && java.util.Objects.equals(dob, other.dob)
                && java.util.Objects.equals(country, other.country);
    }

    /** The cache key: this subject plus every parameter that changes what /match would answer. */
    public String cacheKey(PepSettings settings) {
        String raw = String.join("|", foldedName(), String.valueOf(dob), String.valueOf(country),
                settings.dataset(), settings.algorithm(), String.valueOf(settings.threshold()),
                String.valueOf(settings.limit()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private String foldedName() {
        return name == null ? "" : Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static String tidy(String s) {
        return s == null ? null : s.trim().replaceAll("\\s+", " ");
    }
}
