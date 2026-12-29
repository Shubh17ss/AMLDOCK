package nz.amldock.deal;

/**
 * Where a purchaser's money for the deal comes from - offered on a PURCHASE where a sale asks the
 * vendor's ownership tenure.
 *
 * <p>Optional, and recorded for the file only: it carries no points and {@link DealRiskService}
 * does not read it, so neither an answer nor a blank moves the risk rating or holds up an
 * approval. Codes are stored as strings with no CHECK constraint (V73), so adding one needs no
 * migration; renaming one strands the deals that hold it.
 *
 * <p><strong>Keep in sync with</strong> {@code SOURCES_OF_FUNDS} in the frontend's
 * {@code data/purchaseAnswers.js}.
 */
public enum SourceOfFunds {
    MORTGAGE("Bank mortgage / finance"),
    SAVINGS("Savings / salary"),
    PROPERTY_SALE("Sale of another property"),
    INHERITANCE("Inheritance"),
    BUSINESS_INCOME("Business income"),
    GIFT("Gift from family or a third party"),
    OVERSEAS("Overseas funds"),
    TBC("To be confirmed"),
    CASH("Cash"),
    OTHER("Other");

    private final String label;

    SourceOfFunds(String label) {
        this.label = label;
    }

    public String label() { return label; }
}
