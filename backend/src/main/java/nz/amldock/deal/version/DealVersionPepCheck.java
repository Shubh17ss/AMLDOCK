package nz.amldock.deal.version;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import nz.amldock.pep.PepCheck;
import nz.amldock.pep.PepCheckFields;
import org.springframework.beans.BeanUtils;

/**
 * An owner's PEP result as it stood when the deal was verified: one per owner, their latest.
 *
 * <p>Live runs go on changing after a sign-off, and go altogether when the owner is removed from the
 * deal. This does neither.
 */
@Entity
@Table(name = "deal_version_pep_check")
public class DealVersionPepCheck extends PepCheckFields {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "deal_version_id", nullable = false, updatable = false)
    private Long dealVersionId;

    /** The live owner, as {@link DealVersionNode} names it. */
    @Column(name = "source_node_id", nullable = false, updatable = false)
    private Long sourceNodeId;

    public static DealVersionPepCheck copyOf(PepCheck check, Long dealVersionId) {
        DealVersionPepCheck c = new DealVersionPepCheck();
        BeanUtils.copyProperties(check, c);
        c.dealVersionId = dealVersionId;
        c.sourceNodeId = check.getOwnershipNodeId();
        return c;
    }

    public Long getId() { return id; }
    public Long getDealVersionId() { return dealVersionId; }
    public Long getNodeId() { return sourceNodeId; }
}
