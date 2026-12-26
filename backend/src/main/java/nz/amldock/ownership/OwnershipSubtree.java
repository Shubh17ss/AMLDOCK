package nz.amldock.ownership;

import nz.amldock.common.exception.BadRequestException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * An owner and everyone beneath it: the shareholders of a company, the trustees of a trust, and
 * theirs in turn. What the owner picker shows before an entity is copied, and what the copy takes.
 *
 * <p>Ownership is a graph, not strictly a tree: one person can hold shares in two companies of the
 * same structure. Each node is collected once however many paths reach it, and every edge between
 * collected nodes is kept, so a copy reproduces the shape exactly.
 */
@Component
public class OwnershipSubtree {

    /**
     * Far beyond any real structure, low enough that one click cannot copy a runaway graph. Beyond
     * it the copy is refused rather than cut short: half a structure copied is worse than none.
     */
    public static final int MAX_NODES = 100;

    /**
     * @param root  the owner walked from
     * @param nodes the root first, then everyone beneath it, nearest first
     * @param edges every edge whose parent is in {@code nodes} (so its child is too)
     */
    public record Walk(OwnershipNodeFields root, List<? extends OwnershipNodeFields> nodes,
                       List<? extends OwnershipEdgeFields> edges) {}

    /** One owner beneath the root, as the picker lists them: indented by depth, in tree order. */
    public record Line(Long nodeId, String displayName, NodeType nodeType, int depth,
                       BigDecimal percentage, EdgeRole role) {}

    private final OwnershipNodeRepository nodes;
    private final OwnershipEdgeRepository edges;

    public OwnershipSubtree(OwnershipNodeRepository nodes, OwnershipEdgeRepository edges) {
        this.nodes = nodes;
        this.edges = edges;
    }

    /** The live structure beneath an owner, one query per level. Throws past {@link #MAX_NODES}. */
    public Walk below(OwnershipNode root) {
        return walk(root, edges::findAllByParentNodeIdIn, nodes::findAllById);
    }

    /**
     * Breadth-first from {@code root}, over the live structure or a deal version's copy of one.
     * Both name owners by {@link OwnershipNodeFields#getNodeId()}, which is what edges point at.
     *
     * @param edgesFrom the edges whose parent is one of the given owners
     * @param load      the owners with the given ids, in any order
     */
    public static Walk walk(OwnershipNodeFields root,
                            Function<List<Long>, List<? extends OwnershipEdgeFields>> edgesFrom,
                            Function<List<Long>, List<? extends OwnershipNodeFields>> load) {
        List<Long> order = new ArrayList<>(List.of(root.getNodeId()));
        Set<Long> collected = new HashSet<>(order);
        List<OwnershipEdgeFields> found = new ArrayList<>();
        List<Long> frontier = List.of(root.getNodeId());
        while (!frontier.isEmpty()) {
            List<Long> next = new ArrayList<>();
            for (OwnershipEdgeFields e : edgesFrom.apply(frontier)) {
                found.add(e);
                if (collected.add(e.getChildNodeId())) {
                    order.add(e.getChildNodeId());
                    next.add(e.getChildNodeId());
                }
            }
            if (order.size() > MAX_NODES) {
                throw new BadRequestException("\"" + root.getDisplayName() + "\" has more than " + MAX_NODES
                        + " owners beneath it, which is more than can be copied in one go");
            }
            frontier = next;
        }
        Map<Long, OwnershipNodeFields> byId = byNodeId(load.apply(order));
        List<OwnershipNodeFields> ordered = order.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
        return new Walk(root, ordered, found);
    }

    /**
     * Everyone beneath the root, depth-first in the order the structure shows them, each once at
     * the first place it is reached, with the share and role it is held by there.
     */
    public List<Line> outline(Walk walk) {
        Map<Long, OwnershipNodeFields> byId = byNodeId(walk.nodes());
        Map<Long, List<OwnershipEdgeFields>> byParent = new HashMap<>();
        for (OwnershipEdgeFields e : walk.edges()) {
            byParent.computeIfAbsent(e.getParentNodeId(), k -> new ArrayList<>()).add(e);
        }
        byParent.values().forEach(list -> list.sort(Comparator
                .comparing(OwnershipEdgeFields::getSortOrder, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(OwnershipEdgeFields::getEdgeId)));

        List<Line> out = new ArrayList<>();
        Set<Long> placed = new HashSet<>(Set.of(walk.root().getNodeId()));
        visit(walk.root().getNodeId(), 1, byParent, byId, placed, out);
        return out;
    }

    private static Map<Long, OwnershipNodeFields> byNodeId(List<? extends OwnershipNodeFields> nodes) {
        return nodes.stream().collect(Collectors.toMap(OwnershipNodeFields::getNodeId, Function.identity()));
    }

    private static void visit(Long parentId, int depth, Map<Long, List<OwnershipEdgeFields>> byParent,
                              Map<Long, OwnershipNodeFields> byId, Set<Long> placed, List<Line> out) {
        for (OwnershipEdgeFields e : byParent.getOrDefault(parentId, List.of())) {
            OwnershipNodeFields child = byId.get(e.getChildNodeId());
            if (child == null || !placed.add(child.getNodeId())) continue;
            out.add(new Line(child.getNodeId(), child.getDisplayName(), child.getNodeType(), depth,
                    e.getPercentage(), e.getRole()));
            visit(child.getNodeId(), depth + 1, byParent, byId, placed, out);
        }
    }
}
