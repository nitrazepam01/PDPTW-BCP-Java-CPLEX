package pdp.cuts;

import pdp.colgen.Column;
import pdp.data.PDPTWInstance;

import java.util.*;

/**
 * Manages generation, separation and lifecycle of Subset-Row (SR) cuts within
 * the column-generation framework (Section 4.2 of Gschwind et al. 2018).
 *
 * Separation enumerates the paper's SR(U) family with |U|=3 and l=2, ranks
 * violated candidates deterministically, and keeps at most 60 active cuts.
 * The pricing subproblem queries the active cuts through {@link #getCuts()}
 * and uses their duals (&sigma;) to penalise routes accordingly.
 */
public class CutManager {

    public static final int DEFAULT_MAX_CUTS = 60;

    private final PDPTWInstance instance;
    private final int numRequests;

    private final List<SubsetRowCut> cuts;
    private final List<RobustRow> robustRows;
    private int nextCutId;

    private final int maxSubsetSize;
    private final int maxCuts;
    private final double violationThreshold;
    private int separationRounds;

    public CutManager(PDPTWInstance instance) {
        this(instance, 3, 1e-3, DEFAULT_MAX_CUTS);
    }

    public CutManager(PDPTWInstance instance, int maxSubsetSize, double violationThreshold) {
        this(instance, maxSubsetSize, violationThreshold, DEFAULT_MAX_CUTS);
    }

    public CutManager(PDPTWInstance instance, int maxSubsetSize,
                      double violationThreshold, int maxCuts) {
        this.instance = instance;
        this.numRequests = instance.getNumRequests();
        this.maxSubsetSize = maxSubsetSize;
        this.violationThreshold = violationThreshold;
        this.maxCuts = Math.max(0, maxCuts);
        this.cuts = new ArrayList<>();
        this.robustRows = new ArrayList<>();
        this.nextCutId = 0;
        this.separationRounds = 0;
    }

    public List<SubsetRowCut> getCuts() { return Collections.unmodifiableList(cuts); }

    /** Rows whose coefficients are defined on directed route arcs. */
    public List<RobustRow> getRobustRows() {
        return Collections.unmodifiableList(robustRows);
    }

    public void addRobustRow(RobustRow row) {
        Objects.requireNonNull(row, "row");
        if (!robustRows.contains(row)) robustRows.add(row);
    }

    public int addRobustRows(Collection<RobustRow> rows) {
        if (rows == null) return 0;
        int added = 0;
        for (RobustRow row : rows) {
            int before = robustRows.size();
            addRobustRow(row);
            if (robustRows.size() > before) added++;
        }
        return added;
    }

    public void addCut(SubsetRowCut cut) {
        requirePaperSubsetRowCut(cut);
        if (cuts.size() < maxCuts && !cuts.contains(cut)) {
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
        if (cuts.size() >= maxCuts || maxSubsetSize < 3) return newCuts;

        // Only consider requests that actually appear in the current columns.
        boolean[] present = new boolean[numRequests];
        for (Column col : columns) {
            for (int r : col.getServedRequestArray()) {
                if (r >= 0 && r < numRequests) present[r] = true;
            }
        }
        List<Integer> avail = new ArrayList<>();
        for (int r = 0; r < numRequests; r++) if (present[r]) avail.add(r);

        List<Candidate> candidates = new ArrayList<>();
        if (avail.size() <= 40) {
            for (int a = 0; a < avail.size(); a++) {
                for (int b = a + 1; b < avail.size(); b++) {
                    for (int c = b + 1; c < avail.size(); c++) {
                        int r0 = avail.get(a);
                        int r1 = avail.get(b);
                        int r2 = avail.get(c);
                        Set<Integer> subset = Set.of(r0, r1, r2);
                        double violation = computeViolation(columns, solution, subset);
                        if (violation > violationThreshold
                                && !cuts.contains(new SubsetRowCut(-1, subset, 2))) {
                            candidates.add(new Candidate(r0, r1, r2, violation));
                        }
                    }
                }
            }
        }

        candidates.sort(Comparator
                .comparingDouble(Candidate::violation).reversed()
                .thenComparingInt(Candidate::r0)
                .thenComparingInt(Candidate::r1)
                .thenComparingInt(Candidate::r2));
        int remaining = maxCuts - cuts.size();
        for (int i = 0; i < candidates.size() && i < remaining; i++) {
            Candidate candidate = candidates.get(i);
            SubsetRowCut cut = new SubsetRowCut(nextCutId++, candidate.subset(), 2);
            cuts.add(cut);
            newCuts.add(cut);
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

    private static void requirePaperSubsetRowCut(SubsetRowCut cut) {
        Objects.requireNonNull(cut, "cut");
        if (cut.getL() != 2 || cut.getSubsetRequests().size() != 3) {
            throw new IllegalArgumentException(
                    "Paper SR mode requires l=2 and exactly three requests");
        }
    }

    private record Candidate(int r0, int r1, int r2, double violation) {
        Set<Integer> subset() {
            return Set.of(r0, r1, r2);
        }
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

    /** Total reduced-cost contribution of robust rows on a complete route. */
    public double getRobustContribution(int[] nodeSequence) {
        double contribution = 0.0;
        for (RobustRow row : robustRows) {
            contribution += row.getReducedCostContribution(nodeSequence);
        }
        return contribution;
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
    public int getNumRobustRows() { return robustRows.size(); }
    public int getMaxCuts() { return maxCuts; }
    public int getSeparationRounds() { return separationRounds; }

    /**
     * Robust master row. Coefficients are stored per directed arc and
     * accumulated along a complete route; they must not be reduced to a served
     * request set. Its signed dual contributes -omega * coefficient(route) to
     * pricing, as in Ropke et al. (2009).
     */
    public static final class RobustRow {
        public enum Sense { GE, LE }

        private final int rowId;
        private final String family;
        private final Sense sense;
        private final Map<Long, Double> arcCoefficients;
        private final double rhs;
        private double omega;

        public RobustRow(int rowId, Map<Long, Double> arcCoefficients, double rhs) {
            this(rowId, "ROBUST", Sense.GE, arcCoefficients, rhs);
        }

        public RobustRow(int rowId, String family,
                         Map<Long, Double> arcCoefficients, double rhs) {
            this(rowId, family, Sense.GE, arcCoefficients, rhs);
        }

        public RobustRow(int rowId, String family, Sense sense,
                         Map<Long, Double> arcCoefficients, double rhs) {
            if (arcCoefficients == null) throw new IllegalArgumentException("arcCoefficients");
            if (!Double.isFinite(rhs)) throw new IllegalArgumentException("rhs must be finite");
            this.rowId = rowId;
            this.family = family == null ? "ROBUST" : family;
            this.sense = Objects.requireNonNull(sense, "sense");
            Map<Long, Double> copy = new LinkedHashMap<>();
            for (Map.Entry<Long, Double> entry : arcCoefficients.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null
                        || !Double.isFinite(entry.getValue())) {
                    throw new IllegalArgumentException("arc coefficient must be finite");
                }
                if (Math.abs(entry.getValue()) > 1e-12) {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
            this.arcCoefficients = Collections.unmodifiableMap(copy);
            this.rhs = rhs;
            this.omega = 0.0;
        }

        public static long arcKey(int from, int to) {
            return ((long) from << 32) ^ (to & 0xffffffffL);
        }

        public int getRowId() { return rowId; }
        public String getFamily() { return family; }
        public Sense getSense() { return sense; }
        public Map<Long, Double> getArcCoefficients() { return arcCoefficients; }
        public double getRhs() { return rhs; }
        public double getOmega() { return omega; }

        public void setOmega(double omega) {
            if (!Double.isFinite(omega)) throw new IllegalArgumentException("omega must be finite");
            this.omega = omega;
        }

        public double getArcCoefficient(int from, int to) {
            return arcCoefficients.getOrDefault(arcKey(from, to), 0.0);
        }

        public double getRouteCoefficient(int[] nodeSequence) {
            if (nodeSequence == null) return 0.0;
            double value = 0.0;
            for (int i = 1; i < nodeSequence.length; i++) {
                value += getArcCoefficient(nodeSequence[i - 1], nodeSequence[i]);
            }
            return value;
        }

        public double getReducedCostContribution(int[] nodeSequence) {
            return -omega * getRouteCoefficient(nodeSequence);
        }

        public double getReducedCostContribution(int from, int to) {
            return -omega * getArcCoefficient(from, to);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof RobustRow row)) return false;
            return Double.compare(rhs, row.rhs) == 0 && sense == row.sense
                    && Objects.equals(arcCoefficients, row.arcCoefficients);
        }

        @Override
        public int hashCode() {
            return Objects.hash(sense, arcCoefficients, rhs);
        }

        @Override
        public String toString() {
            return String.format("RobustRow[%d] family=%s sense=%s arcs=%d rhs=%.4f omega=%.4f",
                    rowId, family, sense, arcCoefficients.size(), rhs, omega);
        }
    }
}
