package pdp.cuts;

import pdp.colgen.Column;
import pdp.data.PDPTWInstance;

import java.util.*;

/**
 * Manages generation, separation and lifecycle of Subset-Row (SR) cuts within
 * the column-generation framework (Section 4.2 of Gschwind et al. 2018).
 *
 * Separation scans candidate request subsets S (pairs, and triples when the
 * instance is small enough) and adds an SR(l=2) cut whenever the current
 * fractional LP solution violates it.  The pricing subproblem queries the
 * active cuts through {@link #getCuts()} and uses their duals (&sigma;) to
 * penalise routes accordingly.
 */
public class CutManager {

    private final PDPTWInstance instance;
    private final int numRequests;

    private final List<SubsetRowCut> cuts;
    private int nextCutId;

    private final int maxSubsetSize;        // 2 or 3
    private final double violationThreshold;
    private int separationRounds;

    public CutManager(PDPTWInstance instance) {
        this(instance, 3, 1e-3);
    }

    public CutManager(PDPTWInstance instance, int maxSubsetSize, double violationThreshold) {
        this.instance = instance;
        this.numRequests = instance.getNumRequests();
        this.maxSubsetSize = maxSubsetSize;
        this.violationThreshold = violationThreshold;
        this.cuts = new ArrayList<>();
        this.nextCutId = 0;
        this.separationRounds = 0;
    }

    public List<SubsetRowCut> getCuts() { return Collections.unmodifiableList(cuts); }

    public void addCut(SubsetRowCut cut) {
        if (!cuts.contains(cut)) {
            cuts.add(cut);
        }
    }

    // =====================================================================
    // Separation
    // =====================================================================

    /**
     * Separate violated SR cuts from the current fractional solution.
     * @return the list of newly added cuts
     */
    public List<SubsetRowCut> separateCuts(List<Column> columns, double[] solution) {
        List<SubsetRowCut> newCuts = new ArrayList<>();
        if (solution == null || columns == null) return newCuts;
        separationRounds++;

        // Only consider requests that actually appear in the current columns.
        boolean[] present = new boolean[numRequests];
        for (Column col : columns) {
            for (int r : col.getServedRequestArray()) {
                if (r >= 0 && r < numRequests) present[r] = true;
            }
        }
        List<Integer> avail = new ArrayList<>();
        for (int r = 0; r < numRequests; r++) if (present[r]) avail.add(r);

        // ---- SR(2): pairs ----
        for (int a = 0; a < avail.size(); a++) {
            for (int b = a + 1; b < avail.size(); b++) {
                Set<Integer> subset = new HashSet<>(Arrays.asList(avail.get(a), avail.get(b)));
                double violation = computeViolation(columns, solution, subset);
                if (violation > violationThreshold) {
                    SubsetRowCut cut = new SubsetRowCut(nextCutId++, subset, 2);
                    if (!cuts.contains(cut)) {
                        cuts.add(cut);
                        newCuts.add(cut);
                    }
                }
            }
        }

        // ---- SR(2) over triples (only when tractable) ----
        if (maxSubsetSize >= 3 && avail.size() <= 40) {
            for (int a = 0; a < avail.size(); a++) {
                for (int b = a + 1; b < avail.size(); b++) {
                    for (int c = b + 1; c < avail.size(); c++) {
                        Set<Integer> subset = new HashSet<>(
                                Arrays.asList(avail.get(a), avail.get(b), avail.get(c)));
                        double violation = computeViolation(columns, solution, subset);
                        if (violation > violationThreshold) {
                            SubsetRowCut cut = new SubsetRowCut(nextCutId++, subset, 2);
                            if (!cuts.contains(cut)) {
                                cuts.add(cut);
                                newCuts.add(cut);
                            }
                        }
                    }
                }
            }
        }

        if (!newCuts.isEmpty()) {
            System.out.printf("  [Cuts] Round %d: added %d SR cuts (total %d)%n",
                    separationRounds, newCuts.size(), cuts.size());
        }
        return newCuts;
    }

    /**
     * Violation of an SR(l=2) cut for subset S:
     *   lhs = &Sigma;_k floor(a_k(S)/2) &theta;_k ,  rhs = floor(|S|/2)
     *   violation = lhs - rhs
     */
    private double computeViolation(List<Column> columns, double[] solution, Set<Integer> subset) {
        double lhs = 0.0;
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            if (solution[k] <= 1e-9) continue;
            int count = 0;
            Set<Integer> seen = new HashSet<>();
            for (int r : columns.get(k).getServedRequestArray()) {
                if (subset.contains(r) && seen.add(r)) count++;
            }
            int coeff = count / 2;
            if (coeff > 0) lhs += coeff * solution[k];
        }
        double rhs = Math.floor((double) subset.size() / 2.0);
        return lhs - rhs;
    }

    // =====================================================================
    // Pricing / master support
    // =====================================================================

    /** Total reduced-cost contribution of all active cuts for a served-request set. */
    public double getCutContribution(Set<Integer> servedRequests) {
        double contribution = 0.0;
        for (SubsetRowCut cut : cuts) {
            contribution += cut.getReducedCostContribution(servedRequests);
        }
        return contribution;
    }

    /** Total reduced-cost contribution of all active cuts for a node sequence. */
    public double getCutContribution(int[] nodeSequence) {
        Set<Integer> served = servedRequestsOf(nodeSequence);
        return getCutContribution(served);
    }

    private Set<Integer> servedRequestsOf(int[] nodeSequence) {
        Set<Integer> served = new HashSet<>();
        Set<Integer> pickups = new HashSet<>();
        Set<Integer> deliveries = new HashSet<>();
        for (int node : nodeSequence) {
            if (node <= 0 || node >= instance.getNumNodes() - 1) continue;
            int reqId = instance.getRequestId(node);
            if (reqId < 0 || reqId >= numRequests) continue;
            if (instance.isPickup(node)) pickups.add(reqId);
            else if (instance.isDelivery(node)) deliveries.add(reqId);
        }
        served.addAll(pickups);
        served.retainAll(deliveries);
        return served;
    }

    /** Check whether a route satisfies every active SR cut (always true for elementary routes). */
    public boolean checkFeasibility(int[] nodeSequence) {
        Set<Integer> served = servedRequestsOf(nodeSequence);
        for (SubsetRowCut cut : cuts) {
            if (cut.getCoefficient(served) > cut.getRhs() + 1e-6) return false;
        }
        return true;
    }

    public int getNumCuts() { return cuts.size(); }
    public int getSeparationRounds() { return separationRounds; }
}
