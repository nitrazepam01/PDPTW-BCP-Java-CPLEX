package pdp.labeling;

import pdp.data.*;
import pdp.cuts.SubsetRowCut;
import pdp.branching.BranchingRule;

import java.util.*;

/**
 * Bidirectional labeling pricing solver for the PDPTW ESPPRC subproblem
 * (Sections 3.1-3.4 of Gschwind et al. 2018).
 *
 * Forward and backward labeling are run independently (request-based
 * extension), each with strong dominance.  Compatible forward/backward labels
 * meeting at the same vertex are merged; the merged reduced cost is exact
 * thanks to the &alpha;-split and the merge correction.  Subset-Row cut duals
 * are handled through per-cut relevant-visit counts, and the NG-route
 * relaxation (Section 4.1) is supported through the critical set.
 */
public class BidirectionalLabelingSolver {

    private final PDPTWInstance instance;
    private NGRouteManager ngManager;
    private ResourceExtensionFunction ref;

    private double[] requestDuals;
    private double fleetDual;
    private List<SubsetRowCut> cuts = new ArrayList<>();
    private List<BranchingRule> branchingRules = new ArrayList<>();

    private static final double TOL = 1e-6;
    private static final double AUDIT_TOL = 1e-4;

    /** Count of reduced-cost audit mismatches observed (for verification). */
    public static int auditMismatchCount = 0;

    public BidirectionalLabelingSolver(PDPTWInstance instance) {
        this(instance, null);
    }

    public BidirectionalLabelingSolver(PDPTWInstance instance, NGRouteManager ngManager) {
        this.instance = instance;
        this.ngManager = ngManager;
        this.ref = new ResourceExtensionFunction(instance, ngManager);
        this.requestDuals = new double[instance.getNumRequests()];
        this.fleetDual = 0.0;
    }

    public void setNgManager(NGRouteManager ngManager) {
        this.ngManager = ngManager;
        // Recreate the REF so it references the current ngManager, then re-apply
        // the duals and cuts that were already configured.
        this.ref = new ResourceExtensionFunction(instance, ngManager);
        this.ref.setDuals(requestDuals, fleetDual);
        this.ref.setCuts(cuts);
    }

    public void setDualPrices(double[] requestDuals, double fleetDual) {
        this.requestDuals = requestDuals.clone();
        this.fleetDual = fleetDual;
        this.ref.setDuals(requestDuals, fleetDual);
    }

    public void setCuts(List<SubsetRowCut> cuts) {
        this.cuts = (cuts == null) ? new ArrayList<>() : new ArrayList<>(cuts);
        this.ref.setCuts(this.cuts);
    }

    public void setBranchingRules(List<BranchingRule> rules) {
        this.branchingRules = (rules == null) ? new ArrayList<>() : new ArrayList<>(rules);
    }

    // =====================================================================
    // Pricing
    // =====================================================================

    /** Result of a pricing call: a route (node sequence) with its reduced cost. */
    public static class PricingRoute {
        public final int[] nodes;
        public final double reducedCost;
        public final double cost;
        public PricingRoute(int[] nodes, double reducedCost, double cost) {
            this.nodes = nodes;
            this.reducedCost = reducedCost;
            this.cost = cost;
        }
    }

    public List<PricingRoute> solvePricing() {
        ResourceExtensionFunction r = ref;
        int startDepot = instance.getStartDepotIndex();
        int endDepot = instance.getEndDepotIndex();

        // Safeguards so pricing always terminates even on very large instances
        // (the unoptimised labelling can otherwise explode combinatorially).
        // Both limits are tunable via system properties.
        final long startTime = System.currentTimeMillis();
        final long TIME_LIMIT_MS = Long.getLong("pdp.pricing.timeLimitMs", 20000);
        final int MAX_LABELS = Integer.getInteger("pdp.pricing.maxLabels", 200000);

        // ---- Forward labeling ----
        List<Label> forwardLabels = new ArrayList<>();
        Map<Integer, List<Label>> fwdByNode = new HashMap<>();
        Label fStart = new Label(true, startDepot, 0.0,
                Math.max(0.0, instance.getNode(startDepot).getReadyTime()),
                0.0, new BitSet(), new BitSet(),
                ngManager != null ? ngManager.getInitialCriticalSet() : new BitSet(),
                new int[cuts.size()], Collections.singletonList(startDepot));
        addForward(forwardLabels, fwdByNode, fStart);
        ArrayDeque<Label> fQueue = new ArrayDeque<>();
        fQueue.add(fStart);
        while (!fQueue.isEmpty()) {
            if (forwardLabels.size() > MAX_LABELS
                    || System.currentTimeMillis() - startTime > TIME_LIMIT_MS) break;
            Label lab = fQueue.poll();
            // If complete (open empty, completed non-empty), also try to close at end depot
            if (lab.getOpen().isEmpty() && !lab.getCompleted().isEmpty()) {
                Label closed = r.extendForward(lab, endDepot);
                if (closed != null) addForward(forwardLabels, fwdByNode, closed);
            }
            for (int rId = 0; rId < instance.getNumRequests(); rId++) {
                if (!lab.getOpen().get(rId) && !lab.getCompleted().get(rId)) {
                    if (isArcForbidden(lab.getCurrentNode(), instance.getPickupIndex(rId))) continue;
                    Label nl = r.extendForward(lab, instance.getPickupIndex(rId));
                    if (nl != null && addForward(forwardLabels, fwdByNode, nl)) fQueue.add(nl);
                }
                if (lab.getOpen().get(rId)) {
                    if (isArcForbidden(lab.getCurrentNode(), instance.getDeliveryIndex(rId))) continue;
                    Label nl = r.extendForward(lab, instance.getDeliveryIndex(rId));
                    if (nl != null && addForward(forwardLabels, fwdByNode, nl)) fQueue.add(nl);
                }
            }
        }

        // ---- Backward labeling ----
        List<Label> backwardLabels = new ArrayList<>();
        Map<Integer, List<Label>> bwdByNode = new HashMap<>();
        Label bStart = new Label(false, endDepot, 0.0,
                instance.getNode(endDepot).getDueTime(),
                0.0, new BitSet(), new BitSet(),
                ngManager != null ? ngManager.getInitialCriticalSet() : new BitSet(),
                new int[cuts.size()], Collections.singletonList(endDepot));
        addBackward(backwardLabels, bwdByNode, bStart);
        ArrayDeque<Label> bQueue = new ArrayDeque<>();
        bQueue.add(bStart);
        // Backward labeling gets its OWN time/label budget, independent of forward,
        // so that a slow forward phase cannot starve the backward phase (which
        // would otherwise collapse the bidirectional scheme into unidirectional
        // labelling and miss most improving routes).
        final long bwdStart = System.currentTimeMillis();
        while (!bQueue.isEmpty()) {
            if (backwardLabels.size() > MAX_LABELS
                    || System.currentTimeMillis() - bwdStart > TIME_LIMIT_MS) break;
            Label lab = bQueue.poll();
            if (lab.getOpen().isEmpty() && !lab.getCompleted().isEmpty()) {
                Label closed = r.extendBackward(lab, startDepot);
                if (closed != null) addBackward(backwardLabels, bwdByNode, closed);
            }
            for (int rId = 0; rId < instance.getNumRequests(); rId++) {
                if (!lab.getOpen().get(rId) && !lab.getCompleted().get(rId)) {
                    if (isArcForbidden(instance.getDeliveryIndex(rId), lab.getCurrentNode())) continue;
                    Label nl = r.extendBackward(lab, instance.getDeliveryIndex(rId));
                    if (nl != null && addBackward(backwardLabels, bwdByNode, nl)) bQueue.add(nl);
                }
                if (lab.getOpen().get(rId)) {
                    if (isArcForbidden(instance.getPickupIndex(rId), lab.getCurrentNode())) continue;
                    Label nl = r.extendBackward(lab, instance.getPickupIndex(rId));
                    if (nl != null && addBackward(backwardLabels, bwdByNode, nl)) bQueue.add(nl);
                }
            }
        }

        // ---- Merge ----
        // The naive merge compares every forward label at a node with every
        // backward label at the same node (O(F*B)), which is prohibitive once
        // the label sets grow (e.g. lc101 with tens of thousands of labels).
        // We exploit the fact that two labels can only be compatible if their
        // `open` request sets are complementary at the merge vertex (see
        // openRequestsCompatible).  Indexing the backward labels by their
        // `open` set turns the inner scan into a direct lookup, so only
        // genuinely candidate pairs are ever compared.  This is an exact
        // equivalence: every compatible pair necessarily shares the required
        // `open` set, so no feasible merged route is missed.
        List<PricingRoute> routes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        // Merge guard: the pairwise comparison below has no built-in termination
        // bound and can explode (O(F*B) over compatible pairs) once the label
        // sets grow on large instances, making a single pricing call run for
        // minutes and the whole column-generation loop hang.  Cap it by
        // wall-clock and by total pair count so pricing always returns within a
        // predictable budget.  Bailing out early only means fewer (still valid,
        // negative-reduced-cost) columns are returned -- a sound column-generation
        // step, at the cost of possibly slower RMP convergence on dense instances.
        final long mergeStart = System.currentTimeMillis();
        final long MERGE_TIME_LIMIT = Long.getLong("pdp.pricing.mergeTimeLimitMs", 8000);
        final long MAX_MERGE_PAIRS = Long.getLong("pdp.pricing.maxMergePairs", 30_000_000L);
        long mergePairs = 0;
        boolean mergeAborted = false;
        for (int u = 0; u < instance.getNumNodes() && !mergeAborted; u++) {
            List<Label> fl = fwdByNode.getOrDefault(u, Collections.emptyList());
            List<Label> bl = bwdByNode.getOrDefault(u, Collections.emptyList());
            if (fl.isEmpty() || bl.isEmpty()) continue;

            Map<BitSet, List<Label>> bwdByOpen = new HashMap<>();
            for (Label b : bl) {
                bwdByOpen.computeIfAbsent(b.getOpen(), k -> new ArrayList<>()).add(b);
            }

            for (Label f : fl) {
                BitSet reqOpen = requiredBackwardOpen(u, f.getOpen());
                List<Label> candidates = bwdByOpen.get(reqOpen);
                if (candidates == null) continue;
                for (Label b : candidates) {
                    if (++mergePairs > MAX_MERGE_PAIRS
                            || System.currentTimeMillis() - mergeStart > MERGE_TIME_LIMIT) {
                        mergeAborted = true;
                        break;
                    }
                    if (!compatible(f, b)) continue;
                    List<Integer> route = mergePaths(f, b);
                    double rc = f.getReducedCost() + b.getReducedCost() + mergeCorrection(f, b);
                    if (rc >= -TOL) continue;
                    int[] arr = route.stream().mapToInt(Integer::intValue).toArray();
                    if (!satisfiesBranching(arr)) continue;
                    String key = Arrays.toString(arr);
                    if (seen.contains(key)) continue;
                    seen.add(key);
                    double cost = routeCost(arr);
                    auditReducedCost(arr, rc, cost);
                    routes.add(new PricingRoute(arr, rc, cost));
                }
                if (mergeAborted) break;
            }
        }
        if (mergeAborted) {
            System.err.printf("  [merge] aborted early: pairs=%d elapsed=%dms%n",
                    mergePairs, System.currentTimeMillis() - mergeStart);
        }
        // Partial pricing: to keep the restricted master tractable on larger
        // instances, optionally return only the most-negative-reduced-cost
        // routes.  Adding any subset of negative-reduced-cost columns is a valid
        // column-generation step (convergence is preserved because the single
        // most-negative column is always retained), and it bounds RMP growth so
        // the LP re-solves do not blow up across iterations.  Unlimited by
        // default (0 or negative => no cap).
        final int MAX_ROUTES = Integer.getInteger("pdp.pricing.maxRoutesPerIter", 0);
        if (MAX_ROUTES > 0 && routes.size() > MAX_ROUTES) {
            routes.sort(Comparator.comparingDouble(pr -> pr.reducedCost));
            routes = new ArrayList<>(routes.subList(0, MAX_ROUTES));
        }
        return routes;
    }

    /**
     * The `open` set a backward label must have at merge vertex {@code u} in
     * order to be compatible with a forward label whose `open` set is
     * {@code fOpen}.  Derived directly from {@link #openRequestsCompatible}.
     */
    private BitSet requiredBackwardOpen(int u, BitSet fOpen) {
        Node merge = instance.getNode(u);
        BitSet req = (BitSet) fOpen.clone();
        if (merge.isPickup()) {
            req.clear(merge.getRequestId());
        } else if (merge.isDelivery()) {
            req.set(merge.getRequestId());
        }
        return req;
    }

    // =====================================================================
    // Dominance bookkeeping
    // =====================================================================

    private boolean addForward(List<Label> all, Map<Integer, List<Label>> byNode, Label label) {
        List<Label> bucket = byNode.computeIfAbsent(label.getCurrentNode(), k -> new ArrayList<>());
        for (Label e : bucket) if (e.dominates(label)) return false;
        bucket.removeIf(e -> label.dominates(e));
        bucket.add(label);
        all.add(label);
        return true;
    }

    private boolean addBackward(List<Label> all, Map<Integer, List<Label>> byNode, Label label) {
        List<Label> bucket = byNode.computeIfAbsent(label.getCurrentNode(), k -> new ArrayList<>());
        for (Label e : bucket) if (e.dominates(label)) return false;
        bucket.removeIf(e -> label.dominates(e));
        bucket.add(label);
        all.add(label);
        return true;
    }

    // =====================================================================
    // Merge
    // =====================================================================

    private boolean compatible(Label f, Label b) {
        if (f.getCurrentNode() != b.getCurrentNode()) return false;
        BitSet common = (BitSet) f.getCompleted().clone();
        common.and(b.getCompleted());
        if (!common.isEmpty()) return false;
        if (f.getTime() > b.getTime() + 1e-9) return false;
        if (Math.abs(f.getLoad() - b.getLoad()) > 1e-6) return false;
        return openRequestsCompatible(f, b);
    }

    private boolean openRequestsCompatible(Label f, Label b) {
        int u = f.getCurrentNode();
        Node merge = instance.getNode(u);
        if (merge.isPickup()) {
            BitSet expected = (BitSet) f.getOpen().clone();
            expected.clear(merge.getRequestId());
            return expected.equals(b.getOpen());
        }
        if (merge.isDelivery()) {
            BitSet expected = (BitSet) b.getOpen().clone();
            expected.clear(merge.getRequestId());
            return expected.equals(f.getOpen());
        }
        return f.getOpen().equals(b.getOpen());
    }

    private List<Integer> mergePaths(Label f, Label b) {
        List<Integer> route = new ArrayList<>(f.getVertexIds());
        List<Integer> suffix = b.getVertexIds();
        for (int i = 1; i < suffix.size(); i++) route.add(suffix.get(i));
        return route;
    }

    private double mergeCorrection(Label f, Label b) {
        BitSet intersection = (BitSet) f.getOpen().clone();
        intersection.and(b.getOpen());
        BitSet symDiff = (BitSet) f.getOpen().clone();
        symDiff.or(b.getOpen());
        symDiff.andNot(intersection);
        double corr = requestDualSum(intersection) + 0.5 * requestDualSum(symDiff);
        for (int c = 0; c < cuts.size(); c++) {
            corr += cuts.get(c).mergeCorrection(f.getOpen(), b.getOpen(),
                    f.srVisits(c), b.srVisits(c));
        }
        return corr;
    }

    private double requestDualSum(BitSet mask) {
        double sum = 0.0;
        for (int r = mask.nextSetBit(0); r >= 0; r = mask.nextSetBit(r + 1)) {
            if (r < requestDuals.length) sum += requestDuals[r];
        }
        return sum;
    }

    private double routeCost(int[] arr) {
        double cost = 0.0;
        for (int i = 1; i < arr.length; i++) {
            cost += instance.getTravelTime(arr[i - 1], arr[i]);
        }
        return cost;
    }

    /**
     * Verify that the merged reduced cost equals the direct reduced cost of the
     * route (cost - mu - sum pi_r - sum sigma*coeff).  Mirrors the audit in the
     * reference implementation; a large discrepancy indicates a bug.
     */
    private void auditReducedCost(int[] route, double mergedRc, double cost) {
        Set<Integer> served = servedRequestsOf(route);
        double direct = cost - fleetDual;
        for (int r : served) {
            if (r >= 0 && r < requestDuals.length) direct -= requestDuals[r];
        }
        for (SubsetRowCut cut : cuts) {
            direct += cut.getReducedCostContribution(served);
        }
        if (Math.abs(direct - mergedRc) > AUDIT_TOL) {
            auditMismatchCount++;
            System.err.printf("  [RC-Audit] mismatch route=%s merged=%.4f direct=%.4f diff=%.4f%n",
                    Arrays.toString(route), mergedRc, direct, mergedRc - direct);
        }
    }

    private Set<Integer> servedRequestsOf(int[] route) {
        Set<Integer> pickups = new HashSet<>();
        Set<Integer> deliveries = new HashSet<>();
        for (int node : route) {
            if (node <= 0 || node >= instance.getNumNodes() - 1) continue;
            int reqId = instance.getRequestId(node);
            if (reqId < 0 || reqId >= instance.getNumRequests()) continue;
            if (instance.isPickup(node)) pickups.add(reqId);
            else if (instance.isDelivery(node)) deliveries.add(reqId);
        }
        pickups.retainAll(deliveries);
        return pickups;
    }

    // =====================================================================
    // Branching support
    // =====================================================================

    private boolean isArcForbidden(int from, int to) {
        for (BranchingRule rule : branchingRules) {
            if (rule.getType() == BranchingRule.BranchType.ARC_FORBID
                    && rule.getNodeA() == from && rule.getNodeB() == to) {
                return true;
            }
        }
        return false;
    }

    private boolean satisfiesBranching(int[] arr) {
        for (BranchingRule rule : branchingRules) {
            switch (rule.getType()) {
                case ARC_FORCE:
                    if (!containsArc(arr, rule.getNodeA(), rule.getNodeB())) return false;
                    break;
                case PRECEDENCE: {
                    int posA = positionOfPickup(arr, rule.getRequestA());
                    int posB = positionOfPickup(arr, rule.getRequestB());
                    if (posA >= 0 && posB >= 0) {
                        boolean aBeforeB = posA < posB;
                        if (aBeforeB != rule.isLeftBranch()) return false;
                    }
                    break;
                }
                default:
                    break;
            }
        }
        return true;
    }

    private boolean containsArc(int[] arr, int a, int b) {
        for (int i = 1; i < arr.length; i++) {
            if (arr[i - 1] == a && arr[i] == b) return true;
        }
        return false;
    }

    private int positionOfPickup(int[] arr, int requestId) {
        for (int i = 0; i < arr.length; i++) {
            if (instance.isPickup(arr[i]) && instance.getRequestId(arr[i]) == requestId) return i;
        }
        return -1;
    }
}
