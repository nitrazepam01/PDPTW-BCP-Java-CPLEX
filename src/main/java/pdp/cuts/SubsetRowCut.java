package pdp.cuts;

import java.util.*;

/**
 * Subset-Row (SR) cut for the PDPTW column-generation master problem.
 *
 * Implements the valid inequalities of the paper (Section 4.2, Gschwind et al.
 * 2018; originally Jepsen et al. 2008). For a subset S of requests and an
 * integer parameter l the cut reads
 *     &Sigma;_k  floor( a_k(S) / l )  &theta;_k  &le;  floor( |S| / l )
 * where a_k(S) is the number of requests of S served by route k.
 *
 * The dual value &sigma; of the cut enters the pricing subproblem: a route's
 * reduced cost is penalised by  -&sigma; &middot; coefficient(route).  The
 * pricing adjuster tracks, for every cut, how many "relevant visits" (pickups
 * in the forward direction / deliveries in the backward direction) of requests
 * in S a partial path has made; the coefficient is  relevantVisits / l.
 */
public class SubsetRowCut {

    private final int cutId;
    private final Set<Integer> subsetRequests;   // The subset S of request IDs
    private final int l;                          // parameter l (typically 2)
    private final double rhs;                     // floor(|S| / l)
    private double sigma;                         // dual price (penalty)

    public SubsetRowCut(int cutId, Set<Integer> subsetRequests) {
        this(cutId, subsetRequests, 2);
    }

    public SubsetRowCut(int cutId, Set<Integer> subsetRequests, int l) {
        this.cutId = cutId;
        this.subsetRequests = Collections.unmodifiableSet(new HashSet<>(subsetRequests));
        this.l = l;
        this.rhs = Math.floor((double) this.subsetRequests.size() / l);
        this.sigma = 0.0;
    }

    public int getCutId() { return cutId; }
    public Set<Integer> getSubsetRequests() { return subsetRequests; }
    public int getL() { return l; }
    public double getRhs() { return rhs; }
    public double getSigma() { return sigma; }
    public void setSigma(double s) { this.sigma = s; }

    public boolean containsRequest(int requestId) {
        return subsetRequests.contains(requestId);
    }

    /** Coefficient of this cut for a route serving the given requests. */
    public int getCoefficient(Set<Integer> servedRequests) {
        int count = 0;
        for (int r : subsetRequests) {
            if (servedRequests.contains(r)) count++;
        }
        return count / l;
    }

    /** Coefficient for a route described by its node sequence (request ids 0-based). */
    public int getCoefficientForServedRequests(Collection<Integer> servedRequests) {
        int count = 0;
        Set<Integer> seen = new HashSet<>();
        for (Integer r : servedRequests) {
            if (r != null && subsetRequests.contains(r) && seen.add(r)) count++;
        }
        return count / l;
    }

    /** Reduced-cost contribution of this cut for a route:  -sigma * coefficient. */
    public double getReducedCostContribution(Set<Integer> servedRequests) {
        return -sigma * getCoefficient(servedRequests);
    }

    // =====================================================================
    // Pricing support (subset-row resource state)
    // =====================================================================

    /** Empty relevant-visit count for this cut. */
    public int emptyRelevantVisitCount() { return 0; }

    /**
     * Coefficient derived from a relevant-visit count:  floor(visits / l).
     */
    public int coefficientForRelevantVisits(int relevantVisits) {
        return relevantVisits / l;
    }

    /**
     * Update the relevant-visit count when a pickup (forward) or delivery
     * (backward) of a request in S is visited. Returns the new count.
     */
    public int nextRelevantVisitCount(int currentRelevantVisits, int requestId, boolean isRelevantVertex) {
        if (isRelevantVertex && subsetRequests.contains(requestId)) {
            return currentRelevantVisits + 1;
        }
        return currentRelevantVisits;
    }

    /**
     * Reduced-cost adjustment when the relevant-visit count changes from
     * {@code before} to {@code after}:  -sigma * (coeff(after) - coeff(before)).
     */
    public double transitionAdjustment(int before, int after) {
        int delta = coefficientForRelevantVisits(after) - coefficientForRelevantVisits(before);
        return -sigma * delta;
    }

    /**
     * Merge correction for this cut.  Given the forward and backward open masks
     * (BitSets over request ids) and the relevant-visit counts at the merge
     * point, returns the extra reduced-cost term that must be added to
     * forward.rc + backward.rc so that the combined route has the correct
     * reduced cost.
     *
     * correction = sigma * (fwdCoeff + bwdCoeff - directCoeff)
     *   where directCoeff = floor( (fwdVisits + bwdVisits - openAcrossMerge) / l )
     *         openAcrossMerge = | S & (forwardOpen &cup; backwardOpen) |
     */
    public double mergeCorrection(BitSet forwardOpen, BitSet backwardOpen,
                                  int forwardVisits, int backwardVisits) {
        int openAcrossMerge = 0;
        BitSet union = (BitSet) forwardOpen.clone();
        union.or(backwardOpen);
        for (int r = union.nextSetBit(0); r >= 0; r = union.nextSetBit(r + 1)) {
            if (subsetRequests.contains(r)) openAcrossMerge++;
        }
        int directVisits = forwardVisits + backwardVisits - openAcrossMerge;
        int directCoeff = directVisits / l;
        int fwdCoeff = coefficientForRelevantVisits(forwardVisits);
        int bwdCoeff = coefficientForRelevantVisits(backwardVisits);
        return sigma * (fwdCoeff + bwdCoeff - directCoeff);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SubsetRowCut cut)) return false;
        return l == cut.l && Objects.equals(subsetRequests, cut.subsetRequests);
    }

    @Override
    public int hashCode() {
        return Objects.hash(subsetRequests, l);
    }

    @Override
    public String toString() {
        return String.format("SR-Cut[%d] S=%s l=%d sigma=%.4f", cutId, subsetRequests, l, sigma);
    }
}
