package nz.amldock.ownership;

import nz.amldock.deal.DealRef;
import jakarta.validation.Valid;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.ownership.dto.CreateEdgeRequest;
import nz.amldock.ownership.dto.CopyOwnerRequest;
import nz.amldock.ownership.dto.CreateNodeRequest;
import nz.amldock.ownership.dto.EdgeDto;
import nz.amldock.ownership.dto.NodeDto;
import nz.amldock.ownership.dto.ReorderRequest;
import nz.amldock.ownership.dto.SetRootRequest;
import nz.amldock.ownership.dto.TreeDto;
import nz.amldock.ownership.dto.UpdateEdgeRequest;
import nz.amldock.ownership.dto.UpdateNodeRequest;
import nz.amldock.ownership.dto.VerifyNodeRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/deals/{dealId}/ownership")
public class OwnershipController {

    /**
     * Who builds a deal's ownership structure: the deal's agents (AGENT, AGENT_PA) and the deciders —
     * level 1 across the firm, level 2 (branch admins, sales managers) within their branch.
     * OwnershipService holds each to their reach through DealLifecycleService.assertEditable: an
     * agent only on a deal they created or were added to, and everyone only while it is open (new,
     * in review or on hold).
     */
    private static final String BUILDER_ROLES =
            "hasAnyRole('AGENT','AGENT_PA','AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER',"
                    + "'ADMIN','SALES_MANAGER')";

    /**
     * Who may say an owner has been checked: the deciders only. Building the structure is shared
     * with the agents; signing off the people in it is compliance's call.
     */
    private static final String DECIDER_ROLES =
            "hasAnyRole('AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER','ADMIN','SALES_MANAGER')";

    /** The builders plus ROOT, which may remove what it reads but authors nothing. */
    private static final String DELETE_ROLES =
            "hasAnyRole('ROOT','AGENT','AGENT_PA','AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER',"
                    + "'ADMIN','SALES_MANAGER')";

    private final OwnershipService ownership;
    private final AuditService audit;

    public OwnershipController(OwnershipService ownership, AuditService audit) {
        this.ownership = ownership;
        this.audit = audit;
    }

    /*
     * `side` picks the vendor's structure or the purchaser's, on the endpoints that name a
     * structure rather than a node. The client's side when absent - the vendor's on a sale, the
     * purchaser's on a purchase - so every caller written before the purchaser existed (the mobile
     * app among them) keeps addressing the structure the deal is about.
     * Endpoints that name a node or an edge take the side from it instead.
     */

    @GetMapping
    public TreeDto getTree(@DealRef Long dealId,
                           @RequestParam(required = false) StructureSide side) {
        return ownership.getTree(dealId, side);
    }

    /* ---------- nodes ---------- */

    @PostMapping("/nodes")
    @PreAuthorize(BUILDER_ROLES)
    public NodeDto createNode(@DealRef Long dealId,
                              @RequestParam(required = false) StructureSide side,
                              @Valid @RequestBody CreateNodeRequest req) {
        NodeDto node = ownership.createNode(dealId, side, req);
        audit.record(AuditAction.NODE_CREATED, "OwnershipNode", node.id(),
                "Created " + node.nodeType() + " node \"" + node.displayName() + "\" on deal " + dealId
                        + (side == StructureSide.PURCHASER ? " (purchaser)" : ""));
        return node;
    }

    /**
     * Copies an owner from another of the firm's deals onto this one, with everyone beneath it.
     * Same roles as adding an owner by hand: it is one, many times over.
     */
    @PostMapping("/nodes/copy")
    @PreAuthorize(BUILDER_ROLES)
    public NodeDto copyOwner(@DealRef Long dealId,
                             @RequestParam(required = false) StructureSide side,
                             @Valid @RequestBody CopyOwnerRequest req) {
        OwnershipService.CopiedOwner copied = req.sourceVersionNodeId() != null
                ? ownership.copyPastOwner(dealId, side, req.sourceVersionNodeId())
                : ownership.copyOwner(dealId, side, req.sourceNodeId());
        NodeDto node = copied.node();
        audit.record(AuditAction.NODE_CREATED, "OwnershipNode", node.id(),
                "Copied " + node.nodeType() + " node \"" + node.displayName() + "\" with "
                        + copied.ownersBeneath() + " owner(s) beneath it from deal " + copied.sourceDealId()
                        + (copied.sourceVersionNo() == null ? "" : " version " + copied.sourceVersionNo())
                        + " onto deal " + dealId + (side == StructureSide.PURCHASER ? " (purchaser)" : ""));
        return node;
    }

    @PatchMapping("/nodes/{nodeId}")
    @PreAuthorize(BUILDER_ROLES)
    public NodeDto updateNode(@DealRef Long dealId, @PathVariable Long nodeId,
                              @RequestBody UpdateNodeRequest req) {
        NodeDto node = ownership.updateNode(dealId, nodeId, req);
        audit.record(AuditAction.NODE_UPDATED, "OwnershipNode", node.id(),
                "Updated node \"" + node.displayName() + "\"");
        return node;
    }

    /**
     * Grants a verification on one owner.
     *
     * <p>Narrower than the patch above: agents build the structure, but only the deciders may say
     * an owner in it has been checked. The byline is stamped by the service from the security context, so nothing in
     * the body can decide who gets the credit.
     */
    @PostMapping("/nodes/{nodeId}/verification")
    @PreAuthorize(DECIDER_ROLES)
    public NodeDto verifyNode(@DealRef Long dealId, @PathVariable Long nodeId,
                              @Valid @RequestBody VerifyNodeRequest req) {
        NodeDto node = ownership.verifyNode(dealId, nodeId, req);
        audit.record(AuditAction.NODE_VERIFIED, "OwnershipNode", node.id(),
                node.verificationStatus() == NodeVerificationStatus.VERIFIED_WITH_EXCEPTION
                        ? "Verified node \"" + node.displayName() + "\" with exception: "
                                + node.verificationNotes()
                        : "Verified node \"" + node.displayName() + "\"");
        return node;
    }

    // The same firm-level reviewers that may create and update a node may remove one. The
    // previous gate let an AMLCO build an ownership structure and then refused to let them
    // correct it, which is not a permission boundary so much as a dead end.
    @DeleteMapping("/nodes/{nodeId}")
    @PreAuthorize(DELETE_ROLES)
    public ResponseEntity<Void> deleteNode(@DealRef Long dealId, @PathVariable Long nodeId,
                                           @RequestParam(defaultValue = "false") boolean force) {
        List<Long> removed = ownership.deleteNode(dealId, nodeId, force);
        // The ids rather than a count: a cascade can take nodes the caller never named, and the
        // trail is the only place that record exists once the rows are gone.
        audit.record(AuditAction.NODE_DELETED, "OwnershipNode", nodeId,
                removed.size() == 1
                        ? "Deleted node " + nodeId
                        : "Deleted node " + nodeId + " and " + (removed.size() - 1)
                                + " held up by it",
                "{\"removedNodeIds\":" + removed + "}");
        return ResponseEntity.noContent().build();
    }

    /* ---------- edges ---------- */

    @PostMapping("/edges")
    @PreAuthorize(BUILDER_ROLES)
    public EdgeDto createEdge(@DealRef Long dealId, @Valid @RequestBody CreateEdgeRequest req) {
        EdgeDto edge = ownership.createEdge(dealId, req);
        audit.record(AuditAction.EDGE_CREATED, "OwnershipEdge", edge.id(),
                "Linked node " + edge.parentNodeId() + " → " + edge.childNodeId()
                        + (edge.percentage() != null ? " @ " + edge.percentage() + "%" : "")
                        + (edge.role() != null ? " role=" + edge.role() : ""));
        return edge;
    }

    @PatchMapping("/edges/{edgeId}")
    @PreAuthorize(BUILDER_ROLES)
    public EdgeDto updateEdge(@DealRef Long dealId, @PathVariable Long edgeId,
                              @Valid @RequestBody UpdateEdgeRequest req) {
        EdgeDto edge = ownership.updateEdge(dealId, edgeId, req);
        audit.record(AuditAction.EDGE_UPDATED, "OwnershipEdge", edge.id(),
                "Updated edge " + edge.id());
        return edge;
    }

    @DeleteMapping("/edges/{edgeId}")
    @PreAuthorize(DELETE_ROLES)
    public ResponseEntity<Void> deleteEdge(@DealRef Long dealId, @PathVariable Long edgeId) {
        ownership.deleteEdge(dealId, edgeId);
        audit.record(AuditAction.EDGE_DELETED, "OwnershipEdge", edgeId, "Removed edge " + edgeId);
        return ResponseEntity.noContent().build();
    }

    /* ---------- sibling order ---------- */

    /**
     * Rearranges one owner’s children, or the owners at the top of the chain.
     *
     * <p>One request for the whole sibling group rather than a PATCH per edge: dragging a row two
     * places up renumbers everything it passed, and sending those as separate writes would leave
     * the structure in orders nobody asked for if one of them failed. It returns the whole tree
     * for the same reason — the caller’s copy of the order is stale the moment it drags.
     */
    @PostMapping("/order")
    @PreAuthorize(BUILDER_ROLES)
    public TreeDto reorder(@DealRef Long dealId,
                           @RequestParam(required = false) StructureSide side,
                           @Valid @RequestBody ReorderRequest req) {
        TreeDto tree = ownership.reorderSiblings(dealId, side, req);
        audit.record(AuditAction.STRUCTURE_REORDERED, "OwnershipStructure", tree.ownershipStructureId(),
                req.parentNodeId() == null
                        ? "Reordered the top-level " + (side == StructureSide.PURCHASER ? "purchasers" : "owners")
                                + " of deal " + dealId
                        : "Reordered the children of node " + req.parentNodeId(),
                "{\"order\":" + req.childNodeIds() + "}");
        return tree;
    }

    /* ---------- root ---------- */

    @PostMapping("/root")
    @PreAuthorize(BUILDER_ROLES)
    public TreeDto setRoot(@DealRef Long dealId,
                           @RequestParam(required = false) StructureSide side,
                           @RequestBody SetRootRequest req) {
        TreeDto tree = ownership.setRoot(dealId, side, req.nodeId());
        String where = " of deal " + dealId + (side == StructureSide.PURCHASER ? " (purchaser)" : "");
        audit.record(AuditAction.STRUCTURE_ROOT_CHANGED, "OwnershipStructure", tree.ownershipStructureId(),
                req.nodeId() == null
                        ? "Cleared the root of the ownership structure" + where
                        : "Set node " + req.nodeId() + tree.nodes().stream()
                                .filter(n -> n.id().equals(req.nodeId())).findFirst()
                                .map(n -> " \"" + n.displayName() + "\"").orElse("")
                                + " as the root of the ownership structure" + where);
        return tree;
    }
}
