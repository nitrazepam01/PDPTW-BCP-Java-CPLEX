package pdp.labeling;

import pdp.cuts.SubsetRowCut;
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

    public enum DominanceMode {
        WEAK,
        STRONG,
        HEURISTIC_IGNORE_OPEN
    }

    public enum SrDominanceMode {
        CONSERVATIVE,
        TAILORED
    }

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
    // Exact backward suffix arrival function F(t)=max(t+transit, readyFloor).
    private final boolean durationResourceActive;
    private final double suffixTransitTime;
    private final double suffixReadyFloor;
    private boolean active;

    public Label(boolean isForward, int currentNode, double reducedCost, double time, double load,
                 BitSet completed, BitSet open, BitSet ngCrit, int[] srVisits, List<Integer> path) {
        this(isForward, currentNode, reducedCost, time, load, completed, open, ngCrit,
                srVisits, path, false, 0.0, Double.NEGATIVE_INFINITY);
    }

    public Label(boolean isForward, int currentNode, double reducedCost, double time, double load,
                 BitSet completed, BitSet open, BitSet ngCrit, int[] srVisits, List<Integer> path,
                 boolean durationResourceActive, double suffixTransitTime,
                 double suffixReadyFloor) {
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
        this.durationResourceActive = durationResourceActive;
        this.suffixTransitTime = suffixTransitTime;
        this.suffixReadyFloor = suffixReadyFloor;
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
    public boolean isDurationResourceActive() { return durationResourceActive; }
    public double getSuffixTransitTime() { return suffixTransitTime; }
    public double getSuffixReadyFloor() { return suffixReadyFloor; }
    public boolean isActive() { return active; }

    void deactivate() { active = false; }

    public int srVisits(int cutIndex) { return srVisits[cutIndex]; }

    /** Full node sequence of the partial path (start depot .. current for forward). */
    public List<Integer> getVertexIds() { return new ArrayList<>(path); }

    // === Dominance (Section 3.4) ===
    //
    // Both paper rules use a subset completed state. Strong dominance also
    // permits a subset open state, while weak dominance requires equal open
    // states. The remaining resource and auxiliary-state guards are shared.

    public boolean dominates(Label other) {
        return dominates(other, DominanceMode.STRONG);
    }

    public boolean dominates(Label other, DominanceMode mode) {
        return dominates(other, mode, SrDominanceMode.CONSERVATIVE,
                Collections.emptyList());
    }

    /**
     * Dominance with the SR-resource comparison of Jepsen et al. (2008,
     * Proposition 6).  The tailored rule compares the residual visit count
     * {@code visits mod l}; if this label is closer to the next SR penalty,
     * its reduced cost must absorb at most one additional {@code -sigma}.
     */
    public boolean dominates(Label other, DominanceMode mode,
                             SrDominanceMode srMode, List<SubsetRowCut> cuts) {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(srMode, "srMode");
        if (this.isForward != other.isForward) return false;
        if (this.currentNode != other.currentNode) return false;
        if (this.srVisits.length != other.srVisits.length) return false;

        double dominanceReducedCost = this.reducedCost;
        if (srMode == SrDominanceMode.CONSERVATIVE) {
            for (int i = 0; i < this.srVisits.length; i++) {
                if (this.srVisits[i] != other.srVisits[i]) return false;
            }
        } else {
            if (cuts == null || cuts.size() != this.srVisits.length) return false;
            for (int i = 0; i < this.srVisits.length; i++) {
                SubsetRowCut cut = cuts.get(i);
                int l = cut.getL();
                if (l <= 0) return false;
                double sigma = cut.getSigma();
                if (sigma > 1e-9) {
                    // A <= SR row in this minimization model must have sigma <= 0.
                    // Fall back to the conservative comparison under a bad sign.
                    if (this.srVisits[i] != other.srVisits[i]) return false;
                } else if (sigma < -1e-9
                        && Math.floorMod(this.srVisits[i], l)
                        > Math.floorMod(other.srVisits[i], l)) {
                    dominanceReducedCost -= sigma;
                }
            }
        }
        if (dominanceReducedCost > other.reducedCost + 1e-9) return false;
        if (this.isForward) {
            if (this.time > other.time + 1e-9) return false;
        } else {
            if (this.time + 1e-9 < other.time) return false;
            if (this.durationResourceActive != other.durationResourceActive) return false;
            if (this.durationResourceActive) {
                if (this.suffixTransitTime > other.suffixTransitTime + 1e-9) return false;
                if (this.suffixReadyFloor > other.suffixReadyFloor + 1e-9) return false;
            }
        }
        if (this.load > other.load + 1e-9) return false;
        if (!isSubset(this.completed, other.completed)) return false;
        if (mode != DominanceMode.HEURISTIC_IGNORE_OPEN) {
            if (mode == DominanceMode.WEAK) {
                if (!this.open.equals(other.open)) return false;
            } else if (!isSubset(this.open, other.open)) {
                return false;
            }
        }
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
                && Arrays.equals(srVisits, label.srVisits)
                && durationResourceActive == label.durationResourceActive
                && Double.compare(suffixTransitTime, label.suffixTransitTime) == 0
                && Double.compare(suffixReadyFloor, label.suffixReadyFloor) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(isForward, currentNode, reducedCost, time, load,
                completed, open, ngCrit, Arrays.hashCode(srVisits),
                durationResourceActive, suffixTransitTime, suffixReadyFloor);
    }

    @Override
    public String toString() {
        return String.format("Label[%s node=%d rc=%.2f t=%.1f load=%.1f comp=%d open=%d "
                        + "ng=%d duration=%s/%.1f/%.1f]",
                isForward ? "F" : "B", currentNode, reducedCost, time, load,
                completed.cardinality(), open.cardinality(), ngCrit.cardinality(),
                durationResourceActive, suffixTransitTime, suffixReadyFloor);
    }
}
