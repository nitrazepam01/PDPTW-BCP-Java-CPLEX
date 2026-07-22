package pdp.labeling;

import pdp.data.*;

import java.util.*;

/**
 * A label in the (elementary) bidirectional labeling algorithm for PDPTW.
 *
 * A forward label represents a partial path from the start depot; a backward
 * label represents a partial path from the end depot.  Each label stores the
 * standard ESPPRC resources plus the paper's extensions:
 *  - completed : requests whose pickup AND delivery are on the partial path
 *  - open      : requests picked up (forward) / delivered (backward) but not
 *                yet completed
 *  - ngCrit    : NG-route critical requests (Section 4.1); empty when NG is off
 *  - srVisits  : for each active SR cut, the number of relevant visits
 *                (pickups in the forward / deliveries in the backward direction)
 *                of requests belonging to that cut's subset (Section 4.2)
 *
 * The reduced cost uses the &alpha;-split of Gschwind et al. (2018): forward
 * labels use &alpha;=1, backward labels &alpha;=0, which makes the merged
 * reduced cost exact via the merge correction in
 * {@link BidirectionalLabelingSolver}.
 */
public class Label {

    private final boolean isForward;
    private final int currentNode;          // last vertex (forward) / first vertex (backward)
    private final double reducedCost;
    private final double time;
    private final double load;
    private final BitSet completed;
    private final BitSet open;
    private final BitSet ngCrit;
    private final int[] srVisits;           // length = number of active SR cuts
    private final List<Integer> path;
    private boolean active;

    public Label(boolean isForward, int currentNode, double reducedCost, double time, double load,
                 BitSet completed, BitSet open, BitSet ngCrit, int[] srVisits, List<Integer> path) {
        this.isForward = isForward;
        this.currentNode = currentNode;
        this.reducedCost = reducedCost;
        this.time = time;
        this.load = load;
        this.completed = (BitSet) completed.clone();
        this.open = (BitSet) open.clone();
        this.ngCrit = (BitSet) ngCrit.clone();
        this.srVisits = srVisits.clone();
        this.path = new ArrayList<>(path);
        this.active = true;
    }

    // === Getters ===
    public boolean isForward() { return isForward; }
    public int getCurrentNode() { return currentNode; }
    public double getReducedCost() { return reducedCost; }
    public double getTime() { return time; }
    public double getLoad() { return load; }
    public BitSet getCompleted() { return (BitSet) completed.clone(); }
    public BitSet getOpen() { return (BitSet) open.clone(); }
    public BitSet getNgCrit() { return (BitSet) ngCrit.clone(); }
    public int[] getSrVisits() { return srVisits.clone(); }
    public List<Integer> getPath() { return new ArrayList<>(path); }
    public boolean isActive() { return active; }

    void deactivate() { active = false; }

    public int srVisits(int cutIndex) { return srVisits[cutIndex]; }

    /** Full node sequence of the partial path (start depot .. current for forward). */
    public List<Integer> getVertexIds() { return new ArrayList<>(path); }

    // === Dominance (Section 3.4, strong dominance) ===
    //
    // A label L1 dominates L2 when it reaches the same vertex with no worse
    // resources and subset completed/open states, so L1 has at least as much
    // extension freedom as L2
    // with reduced cost no larger.  Safe because the &alpha;-split reduced-cost
    // matrices satisfy the DTI/PTI triangle inequalities for Euclidean PDPTW.

    public boolean dominates(Label other) {
        if (this.isForward != other.isForward) return false;
        if (this.currentNode != other.currentNode) return false;
        if (this.srVisits.length != other.srVisits.length) return false;
        for (int i = 0; i < this.srVisits.length; i++) {
            if (this.srVisits[i] != other.srVisits[i]) return false;
        }
        if (this.reducedCost > other.reducedCost + 1e-9) return false;
        if (this.isForward) {
            if (this.time > other.time + 1e-9) return false;
        } else {
            if (this.time + 1e-9 < other.time) return false;
        }
        if (this.load > other.load + 1e-9) return false;
        if (!isSubset(this.completed, other.completed)) return false;
        if (!isSubset(this.open, other.open)) return false;
        // NG dominance is not certified in the elementary Phase 2 proof.  Equal
        // critical sets are conservative; with NG disabled both sets are empty.
        if (!this.ngCrit.equals(other.ngCrit)) return false;
        return true;
    }

    private static boolean isSubset(BitSet a, BitSet b) {
        BitSet diff = (BitSet) a.clone();
        diff.andNot(b);
        return diff.isEmpty();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Label label)) return false;
        return isForward == label.isForward
                && currentNode == label.currentNode
                && Double.compare(reducedCost, label.reducedCost) == 0
                && Double.compare(time, label.time) == 0
                && Double.compare(load, label.load) == 0
                && completed.equals(label.completed)
                && open.equals(label.open)
                && ngCrit.equals(label.ngCrit)
                && Arrays.equals(srVisits, label.srVisits);
    }

    @Override
    public int hashCode() {
        return Objects.hash(isForward, currentNode, reducedCost, time, load,
                completed, open, ngCrit, Arrays.hashCode(srVisits));
    }

    @Override
    public String toString() {
        return String.format("Label[%s node=%d rc=%.2f t=%.1f load=%.1f comp=%d open=%d ng=%d]",
                isForward ? "F" : "B", currentNode, reducedCost, time, load,
                completed.cardinality(), open.cardinality(), ngCrit.cardinality());
    }
}
