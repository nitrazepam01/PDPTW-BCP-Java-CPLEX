package pdp.labeling;

import pdp.data.*;

import java.util.*;

/**
 * NG-route relaxation for the PDPTW pricing subproblem (Section 4.1 of
 * Gschwind et al. 2018, originally Baldacci et al. 2011).
 *
 * For each node i we precompute NG(i), the set of requests "close" to i.  A
 * partial path maintains a critical set N(L) of requests that must not be
 * (re)visited.  When node i is visited, NG(i) is added to N(L); when a request
 * is delivered, it is removed from N(L).  A request r cannot be picked up if it
 * already belongs to N(L).  Dominance requires N(L1) &supset; N(L2).
 *
 * The relaxation is optional (and conservative); with an empty manager the
 * labeling degenerates to the exact elementary shortest-path algorithm.
 */
public class NGRouteManager {

    private final PDPTWInstance instance;
    private final int kSize;
    private final List<BitSet> ngSets;   // ngSets[nodeIndex] = requests in NG(nodeIndex)

    public NGRouteManager(PDPTWInstance instance, int kSize) {
        this.instance = instance;
        this.kSize = kSize;
        this.ngSets = buildNGSets();
    }

    private List<BitSet> buildNGSets() {
        int n = instance.getNumNodes();
        List<BitSet> sets = new ArrayList<>(n);
        for (int i = 0; i < n; i++) sets.add(new BitSet());

        for (int i = 0; i < n; i++) {
            Node ni = instance.getNode(i);
            if (ni.isDepot()) continue; // depot has empty NG-set

            // kSize nearest distinct requests to node i
            PriorityQueue<Neighbor> pq = new PriorityQueue<>(
                    Comparator.comparingDouble(ne -> ne.distance));
            for (int j = 0; j < n; j++) {
                Node nj = instance.getNode(j);
                if (i == j || nj.isDepot()) continue;
                pq.add(new Neighbor(j, nj.getRequestId(), instance.getTravelTime(i, j)));
            }
            BitSet ng = new BitSet();
            int added = 0;
            Set<Integer> seen = new HashSet<>();
            while (!pq.isEmpty() && added < kSize) {
                Neighbor nb = pq.poll();
                if (seen.add(nb.requestId)) {
                    ng.set(nb.requestId);
                    added++;
                }
            }
            ng.set(ni.getRequestId()); // always include the node's own request
            sets.set(i, ng);
        }
        return sets;
    }

    /** Update the critical set after visiting {@code nodeId}: N = N &cup; NG(nodeId). */
    public BitSet updateCriticalSet(BitSet critical, int nodeId) {
        BitSet updated = (BitSet) critical.clone();
        updated.or(ngSets.get(nodeId));
        return updated;
    }

    /** Initial critical set (empty: the depot contributes no forbidden requests). */
    public BitSet getInitialCriticalSet() {
        return new BitSet();
    }

    public BitSet getNGSet(int nodeIndex) { return (BitSet) ngSets.get(nodeIndex).clone(); }
    public int getKSize() { return kSize; }

    private static class Neighbor {
        final int nodeIndex;
        final int requestId;
        final double distance;
        Neighbor(int nodeIndex, int requestId, double distance) {
            this.nodeIndex = nodeIndex;
            this.requestId = requestId;
            this.distance = distance;
        }
    }
}
