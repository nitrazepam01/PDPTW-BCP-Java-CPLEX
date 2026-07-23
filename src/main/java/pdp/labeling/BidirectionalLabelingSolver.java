package pdp.labeling;

import pdp.data.*;
import pdp.cuts.CutManager;
import pdp.cuts.SubsetRowCut;
import pdp.branching.BranchingRule;

import java.util.*;

/**
 * Bidirectional labeling pricing solver for the PDPTW ESPPRC subproblem
 * (Sections 3.1-3.4 of Gschwind et al. 2018).
 *
 * Forward and backward labeling are run independently (request-based
 * extension). Forward-only, backward-only, the full bidirectional baseline,
 * and the paper's static time half-way strategies with strong/strong or
 * strong/weak dominance are available. Compatible labels meeting at
 * the same vertex are merged; the merged reduced cost is exact thanks to the
 * &alpha;-split and the merge correction.  Subset-Row cut duals are handled
 * through per-cut relevant-visit counts.  The experimental NG state is kept
 * separate from the elementary exact certificate.
 */
public class BidirectionalLabelingSolver {

    /** Labeling strategies currently implemented and oracle-tested. */
    public enum PricingStrategy {
        BIDIRECTIONAL_FULL,
        BIDIRECTIONAL_STATIC,
        BIDIRECTIONAL_STATIC_SW,
        BIDIRECTIONAL_DYNAMIC,
        BIDIRECTIONAL_DYNAMIC_SW,
        FORWARD_ONLY,
        BACKWARD_ONLY
    }

    private final PDPTWInstance instance;
    private NGRouteManager ngManager;
    private ResourceExtensionFunction ref;

    private double[] requestDuals;
    private double fleetDual;
    private List<SubsetRowCut> cuts = new ArrayList<>();
    private List<CutManager.RobustRow> robustRows = new ArrayList<>();
    private List<BranchingRule> branchingRules = new ArrayList<>();
    private double[] branchingDuals = new double[0];
    private PricingStrategy pricingStrategy;
    private Label.SrDominanceMode srDominanceMode;
    private boolean phaseOneMode;

    public static final double REDUCED_COST_TOLERANCE = 1e-6;
    private static final double AUDIT_TOL = 1e-4;
    private static final double HALFWAY_EPS = 1e-9;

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
        this.pricingStrategy = configuredPricingStrategy();
        this.srDominanceMode = configuredSrDominanceMode();
        this.phaseOneMode = false;
    }

    private static PricingStrategy configuredPricingStrategy() {
        String value = System.getProperty("pdp.pricing.strategy", "BIDIRECTIONAL_FULL");
        try {
            return PricingStrategy.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Unsupported pdp.pricing.strategy: " + value
                            + " (expected BIDIRECTIONAL_FULL, BIDIRECTIONAL_STATIC, "
                            + "BIDIRECTIONAL_STATIC_SW, BIDIRECTIONAL_DYNAMIC, "
                            + "BIDIRECTIONAL_DYNAMIC_SW, FORWARD_ONLY or BACKWARD_ONLY)", ex);
        }
    }

    private static Label.SrDominanceMode configuredSrDominanceMode() {
        String value = System.getProperty("pdp.pricing.srDominance", "TAILORED");
        try {
            return Label.SrDominanceMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Unsupported pdp.pricing.srDominance: " + value
                            + " (expected CONSERVATIVE or TAILORED)", ex);
        }
    }

    public void setPricingStrategy(PricingStrategy strategy) {
        this.pricingStrategy = strategy == null
                ? PricingStrategy.BIDIRECTIONAL_FULL : strategy;
    }

    public PricingStrategy getPricingStrategy() {
        return pricingStrategy;
    }

    public void setSrDominanceMode(Label.SrDominanceMode mode) {
        this.srDominanceMode = mode == null
                ? Label.SrDominanceMode.TAILORED : mode;
    }

    public Label.SrDominanceMode getSrDominanceMode() {
        return srDominanceMode;
    }

    private Label.SrDominanceMode effectiveSrDominanceMode() {
        // Jepsen's proof assumes elementary common-extension closure.  NG paths
        // do not have that certificate, so they retain the conservative guard.
        return ngManager == null
                ? srDominanceMode : Label.SrDominanceMode.CONSERVATIVE;
    }

    public void setNgManager(NGRouteManager ngManager) {
        this.ngManager = ngManager;
        // Recreate the REF so it references the current ngManager, then re-apply
        // the duals and cuts that were already configured.
        this.ref = new ResourceExtensionFunction(instance, ngManager);
        this.ref.setZeroTravelCost(phaseOneMode);
        this.ref.setDuals(requestDuals, fleetDual);
        this.ref.setCuts(cuts);
        this.ref.setRobustRows(robustRows);
        this.ref.setBranchingRules(branchingRules);
        this.ref.setBranchingDuals(branchingDuals);
    }

    public void setDualPrices(double[] requestDuals, double fleetDual) {
        this.requestDuals = requestDuals.clone();
        this.fleetDual = fleetDual;
        this.ref.setDuals(requestDuals, fleetDual);
    }

    /** Use zero real-route objective costs while the master minimizes artificials. */
    public void setPhaseOneMode(boolean phaseOneMode) {
        this.phaseOneMode = phaseOneMode;
        this.ref.setZeroTravelCost(phaseOneMode);
    }

    public void setCuts(List<SubsetRowCut> cuts) {
        this.cuts = (cuts == null) ? new ArrayList<>() : new ArrayList<>(cuts);
        this.ref.setCuts(this.cuts);
    }

    public void setRobustRows(List<CutManager.RobustRow> robustRows) {
        this.robustRows = robustRows == null
                ? new ArrayList<>() : new ArrayList<>(robustRows);
        this.ref.setRobustRows(this.robustRows);
    }

    public void setBranchingRules(List<BranchingRule> rules) {
        this.branchingRules = (rules == null) ? new ArrayList<>() : new ArrayList<>(rules);
        this.ref.setBranchingRules(this.branchingRules);
    }

    public void setBranchingDuals(double[] duals) {
        this.branchingDuals = duals == null ? new double[0] : duals.clone();
        this.ref.setBranchingDuals(this.branchingDuals);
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

    public enum PricingTermination {
        COMPLETE,
        FORWARD_TIME_LIMIT,
        FORWARD_LABEL_LIMIT,
        BACKWARD_TIME_LIMIT,
        BACKWARD_LABEL_LIMIT,
        MERGE_TIME_LIMIT,
        MERGE_PAIR_LIMIT,
        ROUTE_RETURN_LIMIT,
        INTERRUPTED,
        NUMERICAL_ERROR
    }

    /** Immutable counters and timings for one pricing call. */
    public static class PricingStats {
        private final long forwardLabelsCreated;
        private final long backwardLabelsCreated;
        private final long forwardLabelsProcessed;
        private final long backwardLabelsProcessed;
        private final long forwardLabelsDominated;
        private final long backwardLabelsDominated;
        private final long forwardLabelsAccepted;
        private final long backwardLabelsAccepted;
        private final long forwardLabelsRejectedDominated;
        private final long backwardLabelsRejectedDominated;
        private final long forwardLabelsRetired;
        private final long backwardLabelsRetired;
        private final long forwardInactiveLabelsSkipped;
        private final long backwardInactiveLabelsSkipped;
        private final long mergePairsChecked;
        private final long forwardTimeMs;
        private final long backwardTimeMs;
        private final long mergeTimeMs;
        private final int routesFound;
        private final int routesReturned;
        private final boolean routeReturnLimitApplied;
        private final PricingStrategy pricingStrategy;
        private final Label.DominanceMode forwardDominanceMode;
        private final Label.DominanceMode backwardDominanceMode;
        private final Label.SrDominanceMode srDominanceMode;
        private final double halfwayTime;
        private final double forwardHalfwayBoundary;
        private final double backwardHalfwayBoundary;
        private final long forwardHalfwayUpdates;
        private final long backwardHalfwayUpdates;
        private final long forwardDirectionSelections;
        private final long backwardDirectionSelections;
        private final long directionSelectionTies;
        private final int maxForwardPendingLabels;
        private final int maxBackwardPendingLabels;
        private final long forwardBoundaryLabelsAccepted;
        private final long backwardBoundaryLabelsAccepted;
        private final long forwardMergeCandidates;
        private final double maxForwardExpandedTime;
        private final double minBackwardExpandedLatestTime;

        private PricingStats(MutablePricingStats stats) {
            this.forwardLabelsCreated = stats.forwardLabelsCreated;
            this.backwardLabelsCreated = stats.backwardLabelsCreated;
            this.forwardLabelsProcessed = stats.forwardLabelsProcessed;
            this.backwardLabelsProcessed = stats.backwardLabelsProcessed;
            this.forwardLabelsDominated = stats.forwardLabelsDominated;
            this.backwardLabelsDominated = stats.backwardLabelsDominated;
            this.forwardLabelsAccepted = stats.forwardLabelsAccepted;
            this.backwardLabelsAccepted = stats.backwardLabelsAccepted;
            this.forwardLabelsRejectedDominated = stats.forwardLabelsRejectedDominated;
            this.backwardLabelsRejectedDominated = stats.backwardLabelsRejectedDominated;
            this.forwardLabelsRetired = stats.forwardLabelsRetired;
            this.backwardLabelsRetired = stats.backwardLabelsRetired;
            this.forwardInactiveLabelsSkipped = stats.forwardInactiveLabelsSkipped;
            this.backwardInactiveLabelsSkipped = stats.backwardInactiveLabelsSkipped;
            this.mergePairsChecked = stats.mergePairsChecked;
            this.forwardTimeMs = stats.forwardTimeMs;
            this.backwardTimeMs = stats.backwardTimeMs;
            this.mergeTimeMs = stats.mergeTimeMs;
            this.routesFound = stats.routesFound;
            this.routesReturned = stats.routesReturned;
            this.routeReturnLimitApplied = stats.routeReturnLimitApplied;
            this.pricingStrategy = stats.pricingStrategy;
            this.forwardDominanceMode = stats.forwardDominanceMode;
            this.backwardDominanceMode = stats.backwardDominanceMode;
            this.srDominanceMode = stats.srDominanceMode;
            this.halfwayTime = stats.halfwayTime;
            this.forwardHalfwayBoundary = stats.forwardHalfwayBoundary;
            this.backwardHalfwayBoundary = stats.backwardHalfwayBoundary;
            this.forwardHalfwayUpdates = stats.forwardHalfwayUpdates;
            this.backwardHalfwayUpdates = stats.backwardHalfwayUpdates;
            this.forwardDirectionSelections = stats.forwardDirectionSelections;
            this.backwardDirectionSelections = stats.backwardDirectionSelections;
            this.directionSelectionTies = stats.directionSelectionTies;
            this.maxForwardPendingLabels = stats.maxForwardPendingLabels;
            this.maxBackwardPendingLabels = stats.maxBackwardPendingLabels;
            this.forwardBoundaryLabelsAccepted = stats.forwardBoundaryLabelsAccepted;
            this.backwardBoundaryLabelsAccepted = stats.backwardBoundaryLabelsAccepted;
            this.forwardMergeCandidates = stats.forwardMergeCandidates;
            this.maxForwardExpandedTime = stats.maxForwardExpandedTime;
            this.minBackwardExpandedLatestTime = stats.minBackwardExpandedLatestTime;
        }

        public long getForwardLabelsCreated() { return forwardLabelsCreated; }
        public long getBackwardLabelsCreated() { return backwardLabelsCreated; }
        public long getForwardLabelsProcessed() { return forwardLabelsProcessed; }
        public long getBackwardLabelsProcessed() { return backwardLabelsProcessed; }
        public long getForwardLabelsDominated() { return forwardLabelsDominated; }
        public long getBackwardLabelsDominated() { return backwardLabelsDominated; }
        public long getForwardLabelsAccepted() { return forwardLabelsAccepted; }
        public long getBackwardLabelsAccepted() { return backwardLabelsAccepted; }
        public long getForwardLabelsRejectedDominated() { return forwardLabelsRejectedDominated; }
        public long getBackwardLabelsRejectedDominated() { return backwardLabelsRejectedDominated; }
        public long getForwardLabelsRetired() { return forwardLabelsRetired; }
        public long getBackwardLabelsRetired() { return backwardLabelsRetired; }
        public long getForwardInactiveLabelsSkipped() { return forwardInactiveLabelsSkipped; }
        public long getBackwardInactiveLabelsSkipped() { return backwardInactiveLabelsSkipped; }
        public long getMergePairsChecked() { return mergePairsChecked; }
        public long getForwardTimeMs() { return forwardTimeMs; }
        public long getBackwardTimeMs() { return backwardTimeMs; }
        public long getMergeTimeMs() { return mergeTimeMs; }
        public int getRoutesFound() { return routesFound; }
        public int getRoutesReturned() { return routesReturned; }
        public boolean isRouteReturnLimitApplied() { return routeReturnLimitApplied; }
        public PricingStrategy getPricingStrategy() { return pricingStrategy; }
        public Label.DominanceMode getForwardDominanceMode() { return forwardDominanceMode; }
        public Label.DominanceMode getBackwardDominanceMode() { return backwardDominanceMode; }
        public Label.SrDominanceMode getSrDominanceMode() { return srDominanceMode; }
        public double getHalfwayTime() { return halfwayTime; }
        public double getForwardHalfwayBoundary() { return forwardHalfwayBoundary; }
        public double getBackwardHalfwayBoundary() { return backwardHalfwayBoundary; }
        public long getForwardHalfwayUpdates() { return forwardHalfwayUpdates; }
        public long getBackwardHalfwayUpdates() { return backwardHalfwayUpdates; }
        public long getForwardDirectionSelections() { return forwardDirectionSelections; }
        public long getBackwardDirectionSelections() { return backwardDirectionSelections; }
        public long getDirectionSelectionTies() { return directionSelectionTies; }
        public int getMaxForwardPendingLabels() { return maxForwardPendingLabels; }
        public int getMaxBackwardPendingLabels() { return maxBackwardPendingLabels; }
        public long getForwardBoundaryLabelsAccepted() { return forwardBoundaryLabelsAccepted; }
        public long getBackwardBoundaryLabelsAccepted() { return backwardBoundaryLabelsAccepted; }
        public long getForwardMergeCandidates() { return forwardMergeCandidates; }
        public double getMaxForwardExpandedTime() { return maxForwardExpandedTime; }
        public double getMinBackwardExpandedLatestTime() { return minBackwardExpandedLatestTime; }
    }

    /** Pricing routes plus an explicit completeness certificate. */
    public static class PricingResult {
        private final List<PricingRoute> routes;
        private final PricingTermination termination;
        private final Set<PricingTermination> triggeredLimits;
        private final boolean exhaustive;
        private final boolean negativeColumnFound;
        private final double bestReducedCost;
        private final PricingStats stats;

        private PricingResult(List<PricingRoute> routes,
                              EnumSet<PricingTermination> triggeredLimits,
                              double bestReducedCost,
                              MutablePricingStats stats) {
            this.routes = Collections.unmodifiableList(new ArrayList<>(routes));
            EnumSet<PricingTermination> limits = triggeredLimits.isEmpty()
                    ? EnumSet.noneOf(PricingTermination.class)
                    : EnumSet.copyOf(triggeredLimits);
            this.triggeredLimits = Collections.unmodifiableSet(limits);
            this.termination = limits.isEmpty()
                    ? PricingTermination.COMPLETE
                    : limits.iterator().next();
            this.exhaustive = limits.isEmpty();
            this.negativeColumnFound = !routes.isEmpty();
            this.bestReducedCost = bestReducedCost;
            this.stats = new PricingStats(stats);
        }

        public List<PricingRoute> getRoutes() { return routes; }
        public PricingTermination getTermination() { return termination; }
        public Set<PricingTermination> getTriggeredLimits() { return triggeredLimits; }
        public boolean isExhaustive() { return exhaustive; }
        public boolean isNegativeColumnFound() { return negativeColumnFound; }
        public double getBestReducedCost() { return bestReducedCost; }
        public PricingStats getStats() { return stats; }
    }

    private static class MutablePricingStats {
        long forwardLabelsCreated;
        long backwardLabelsCreated;
        long forwardLabelsProcessed;
        long backwardLabelsProcessed;
        long forwardLabelsDominated;
        long backwardLabelsDominated;
        long forwardLabelsAccepted;
        long backwardLabelsAccepted;
        long forwardLabelsRejectedDominated;
        long backwardLabelsRejectedDominated;
        long forwardLabelsRetired;
        long backwardLabelsRetired;
        long forwardInactiveLabelsSkipped;
        long backwardInactiveLabelsSkipped;
        long mergePairsChecked;
        long forwardTimeMs;
        long backwardTimeMs;
        long mergeTimeMs;
        int routesFound;
        int routesReturned;
        boolean routeReturnLimitApplied;
        PricingStrategy pricingStrategy;
        Label.DominanceMode forwardDominanceMode;
        Label.DominanceMode backwardDominanceMode;
        Label.SrDominanceMode srDominanceMode;
        double halfwayTime = Double.NaN;
        double forwardHalfwayBoundary = Double.NaN;
        double backwardHalfwayBoundary = Double.NaN;
        long forwardHalfwayUpdates;
        long backwardHalfwayUpdates;
        long forwardDirectionSelections;
        long backwardDirectionSelections;
        long directionSelectionTies;
        int maxForwardPendingLabels;
        int maxBackwardPendingLabels;
        long forwardBoundaryLabelsAccepted;
        long backwardBoundaryLabelsAccepted;
        long forwardMergeCandidates;
        double maxForwardExpandedTime = Double.NEGATIVE_INFINITY;
        double minBackwardExpandedLatestTime = Double.POSITIVE_INFINITY;
    }

    public PricingResult solvePricing() {
        ResourceExtensionFunction r = ref;
        int startDepot = instance.getStartDepotIndex();
        int endDepot = instance.getEndDepotIndex();
        final PricingStrategy strategy = pricingStrategy;
        if (usesDynamicHalfway(strategy)) {
            return solveDynamicPricing(strategy);
        }
        final Label.DominanceMode forwardDominanceMode =
                forwardDominanceMode(strategy);
        final Label.DominanceMode backwardDominanceMode =
                backwardDominanceMode(strategy);
        MutablePricingStats stats = new MutablePricingStats();
        stats.pricingStrategy = strategy;
        stats.forwardDominanceMode = forwardDominanceMode;
        stats.backwardDominanceMode = backwardDominanceMode;
        stats.srDominanceMode = effectiveSrDominanceMode();
        EnumSet<PricingTermination> triggeredLimits =
                EnumSet.noneOf(PricingTermination.class);

        final boolean staticHalfway = usesStaticHalfway(strategy);
        final double halfway = (instance.getNode(startDepot).getReadyTime()
                + instance.getNode(endDepot).getDueTime()) / 2.0;
        if (staticHalfway) {
            stats.halfwayTime = halfway;
            stats.forwardHalfwayBoundary = halfway;
            stats.backwardHalfwayBoundary = halfway;
        }

        // Safeguards so pricing always terminates even on very large instances
        // (the unoptimised labelling can otherwise explode combinatorially).
        // Both limits are tunable via system properties.
        final long fwdStart = System.currentTimeMillis();
        final long TIME_LIMIT_MS = Long.getLong("pdp.pricing.timeLimitMs", 20000);
        final int MAX_LABELS = Integer.getInteger("pdp.pricing.maxLabels", 200000);

        // ---- Forward labeling ----
        List<Label> forwardLabels = new ArrayList<>();
        Map<Integer, List<Label>> fwdByNode = new HashMap<>();
        Label fStart = new Label(true, startDepot, 0.0,
                instance.getNode(startDepot).getReadyTime(),
                0.0, new BitSet(), new BitSet(),
                ngManager != null ? ngManager.getInitialCriticalSet() : new BitSet(),
                new int[cuts.size()], Collections.singletonList(startDepot));
        addForward(forwardLabels, fwdByNode, fStart, forwardDominanceMode, stats);
        ArrayDeque<Label> fQueue = new ArrayDeque<>();
        if (shouldPropagateForward(fStart, halfway, strategy)) {
            fQueue.add(fStart);
        } else if (staticHalfway) {
            stats.forwardBoundaryLabelsAccepted++;
        }
        while (!fQueue.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) {
                triggeredLimits.add(PricingTermination.INTERRUPTED);
                break;
            }
            if (MAX_LABELS > 0 && forwardLabels.size() >= MAX_LABELS) {
                triggeredLimits.add(PricingTermination.FORWARD_LABEL_LIMIT);
                break;
            }
            if (TIME_LIMIT_MS >= 0 && System.currentTimeMillis() - fwdStart > TIME_LIMIT_MS) {
                triggeredLimits.add(PricingTermination.FORWARD_TIME_LIMIT);
                break;
            }
            Label lab = fQueue.poll();
            if (!lab.isActive()) {
                stats.forwardInactiveLabelsSkipped++;
                continue;
            }
            stats.forwardLabelsProcessed++;
            stats.maxForwardExpandedTime = Math.max(stats.maxForwardExpandedTime, lab.getTime());
            // If complete (open empty, completed non-empty), also try to close at end depot
            if (lab.getOpen().isEmpty() && !lab.getCompleted().isEmpty()
                    && !isArcForbidden(lab.getCurrentNode(), endDepot)) {
                Label closed = r.extendForward(lab, endDepot);
                if (closed != null) addForward(forwardLabels, fwdByNode, closed,
                        forwardDominanceMode, stats);
            }
            for (int rId = 0; rId < instance.getNumRequests(); rId++) {
                if (!lab.getOpen().get(rId) && !lab.getCompleted().get(rId)) {
                    if (isArcForbidden(lab.getCurrentNode(), instance.getPickupIndex(rId))) continue;
                    Label nl = r.extendForward(lab, instance.getPickupIndex(rId));
                    if (nl != null && addForward(forwardLabels, fwdByNode, nl,
                            forwardDominanceMode, stats)) {
                        if (shouldPropagateForward(nl, halfway, strategy)) fQueue.add(nl);
                        else stats.forwardBoundaryLabelsAccepted++;
                    }
                }
                if (lab.getOpen().get(rId)) {
                    if (isArcForbidden(lab.getCurrentNode(), instance.getDeliveryIndex(rId))) continue;
                    Label nl = r.extendForward(lab, instance.getDeliveryIndex(rId));
                    if (nl != null && addForward(forwardLabels, fwdByNode, nl,
                            forwardDominanceMode, stats)) {
                        if (shouldPropagateForward(nl, halfway, strategy)) fQueue.add(nl);
                        else stats.forwardBoundaryLabelsAccepted++;
                    }
                }
            }
        }
        stats.forwardTimeMs = System.currentTimeMillis() - fwdStart;

        // ---- Backward labeling ----
        List<Label> backwardLabels = new ArrayList<>();
        Map<Integer, List<Label>> bwdByNode = new HashMap<>();
        Label bStart = new Label(false, endDepot, 0.0,
                instance.getNode(endDepot).getDueTime(),
                0.0, new BitSet(), new BitSet(),
                ngManager != null ? ngManager.getInitialCriticalSet() : new BitSet(),
                new int[cuts.size()], Collections.singletonList(endDepot),
                r.isDurationResourceActive(), 0.0,
                instance.getNode(endDepot).getReadyTime());
        addBackward(backwardLabels, bwdByNode, bStart, backwardDominanceMode, stats);
        ArrayDeque<Label> bQueue = new ArrayDeque<>();
        if (shouldPropagateBackward(bStart, halfway, strategy)) {
            bQueue.add(bStart);
        } else if (staticHalfway) {
            stats.backwardBoundaryLabelsAccepted++;
        }
        // Backward labeling gets its OWN time/label budget, independent of forward,
        // so that a slow forward phase cannot starve the backward phase (which
        // would otherwise collapse the bidirectional scheme into unidirectional
        // labelling and miss most improving routes).
        final long bwdStart = System.currentTimeMillis();
        while (!bQueue.isEmpty() && !Thread.currentThread().isInterrupted()) {
            if (MAX_LABELS > 0 && backwardLabels.size() >= MAX_LABELS) {
                triggeredLimits.add(PricingTermination.BACKWARD_LABEL_LIMIT);
                break;
            }
            if (TIME_LIMIT_MS >= 0 && System.currentTimeMillis() - bwdStart > TIME_LIMIT_MS) {
                triggeredLimits.add(PricingTermination.BACKWARD_TIME_LIMIT);
                break;
            }
            Label lab = bQueue.poll();
            if (!lab.isActive()) {
                stats.backwardInactiveLabelsSkipped++;
                continue;
            }
            stats.backwardLabelsProcessed++;
            stats.minBackwardExpandedLatestTime = Math.min(
                    stats.minBackwardExpandedLatestTime, lab.getTime());
            if (lab.getOpen().isEmpty() && !lab.getCompleted().isEmpty()
                    && !isArcForbidden(startDepot, lab.getCurrentNode())) {
                Label closed = r.extendBackward(lab, startDepot);
                if (closed != null) addBackward(backwardLabels, bwdByNode, closed,
                        backwardDominanceMode, stats);
            }
            for (int rId = 0; rId < instance.getNumRequests(); rId++) {
                if (!lab.getOpen().get(rId) && !lab.getCompleted().get(rId)) {
                    if (isArcForbidden(instance.getDeliveryIndex(rId), lab.getCurrentNode())) continue;
                    Label nl = r.extendBackward(lab, instance.getDeliveryIndex(rId));
                    if (nl != null && addBackward(backwardLabels, bwdByNode, nl,
                            backwardDominanceMode, stats)) {
                        if (shouldPropagateBackward(nl, halfway, strategy)) bQueue.add(nl);
                        else stats.backwardBoundaryLabelsAccepted++;
                    }
                }
                if (lab.getOpen().get(rId)) {
                    if (isArcForbidden(instance.getPickupIndex(rId), lab.getCurrentNode())) continue;
                    Label nl = r.extendBackward(lab, instance.getPickupIndex(rId));
                    if (nl != null && addBackward(backwardLabels, bwdByNode, nl,
                            backwardDominanceMode, stats)) {
                        if (shouldPropagateBackward(nl, halfway, strategy)) bQueue.add(nl);
                        else stats.backwardBoundaryLabelsAccepted++;
                    }
                }
            }
        }
        if (Thread.currentThread().isInterrupted()) {
            triggeredLimits.add(PricingTermination.INTERRUPTED);
        }
        stats.backwardTimeMs = System.currentTimeMillis() - bwdStart;

        return finishPricing(fwdByNode, bwdByNode, stats, triggeredLimits,
                strategy, halfway, endDepot);
    }

    /**
     * Tilk et al. (2017) Algorithm 1 for the PDPTW time resource.  The two
     * label queues are processed in opposite monotone orders and the next
     * direction is selected from the number of currently unprocessed active
     * labels.  Boundary labels remain in the node buckets and are polled, but
     * are not extended once they violate the current one-sided bound.
     */
    private PricingResult solveDynamicPricing(PricingStrategy strategy) {
        final ResourceExtensionFunction r = ref;
        final int startDepot = instance.getStartDepotIndex();
        final int endDepot = instance.getEndDepotIndex();
        final Label.DominanceMode forwardMode = forwardDominanceMode(strategy);
        final Label.DominanceMode backwardMode = backwardDominanceMode(strategy);
        final MutablePricingStats stats = new MutablePricingStats();
        stats.pricingStrategy = strategy;
        stats.forwardDominanceMode = forwardMode;
        stats.backwardDominanceMode = backwardMode;
        stats.srDominanceMode = effectiveSrDominanceMode();
        final EnumSet<PricingTermination> triggeredLimits =
                EnumSet.noneOf(PricingTermination.class);

        final long labelStart = System.currentTimeMillis();
        final long timeLimitMs = Long.getLong("pdp.pricing.timeLimitMs", 20000);
        final int maxLabels = Integer.getInteger("pdp.pricing.maxLabels", 200000);

        final List<Label> forwardLabels = new ArrayList<>();
        final Map<Integer, List<Label>> fwdByNode = new HashMap<>();
        final List<Label> backwardLabels = new ArrayList<>();
        final Map<Integer, List<Label>> bwdByNode = new HashMap<>();

        final Label fStart = new Label(true, startDepot, 0.0,
                instance.getNode(startDepot).getReadyTime(),
                0.0, new BitSet(), new BitSet(),
                ngManager != null ? ngManager.getInitialCriticalSet() : new BitSet(),
                new int[cuts.size()], Collections.singletonList(startDepot));
        final Label bStart = new Label(false, endDepot, 0.0,
                instance.getNode(endDepot).getDueTime(), 0.0,
                new BitSet(), new BitSet(),
                ngManager != null ? ngManager.getInitialCriticalSet() : new BitSet(),
                new int[cuts.size()], Collections.singletonList(endDepot),
                r.isDurationResourceActive(), 0.0,
                instance.getNode(endDepot).getReadyTime());
        addForward(forwardLabels, fwdByNode, fStart, forwardMode, stats);
        addBackward(backwardLabels, bwdByNode, bStart, backwardMode, stats);

        final PriorityQueue<Label> fQueue = new PriorityQueue<>(
                Comparator.comparingDouble(Label::getTime));
        final PriorityQueue<Label> bQueue = new PriorityQueue<>(
                Comparator.comparingDouble(Label::getTime).reversed());
        fQueue.add(fStart);
        bQueue.add(bStart);

        double forwardBound = bStart.getTime();
        double backwardBound = fStart.getTime();
        stats.forwardHalfwayBoundary = forwardBound;
        stats.backwardHalfwayBoundary = backwardBound;

        long forwardNanos = 0L;
        long backwardNanos = 0L;
        while (true) {
            stats.forwardInactiveLabelsSkipped += purgeInactive(fQueue);
            stats.backwardInactiveLabelsSkipped += purgeInactive(bQueue);
            int forwardPending = fQueue.size();
            int backwardPending = bQueue.size();
            stats.maxForwardPendingLabels = Math.max(stats.maxForwardPendingLabels, forwardPending);
            stats.maxBackwardPendingLabels = Math.max(stats.maxBackwardPendingLabels, backwardPending);
            if (forwardPending == 0 && backwardPending == 0) break;
            if (Thread.currentThread().isInterrupted()) {
                triggeredLimits.add(PricingTermination.INTERRUPTED);
                break;
            }

            final boolean chooseForward = backwardPending == 0
                    || (forwardPending > 0 && forwardPending <= backwardPending);
            if (forwardPending > 0 && backwardPending > 0
                    && forwardPending == backwardPending) {
                stats.directionSelectionTies++;
            }

            if (timeLimitMs >= 0
                    && System.currentTimeMillis() - labelStart > timeLimitMs) {
                triggeredLimits.add(chooseForward
                        ? PricingTermination.FORWARD_TIME_LIMIT
                        : PricingTermination.BACKWARD_TIME_LIMIT);
                break;
            }

            if (chooseForward) {
                stats.forwardDirectionSelections++;
                if (maxLabels > 0 && forwardLabels.size() >= maxLabels) {
                    triggeredLimits.add(PricingTermination.FORWARD_LABEL_LIMIT);
                    break;
                }
                Label lab = fQueue.poll();
                if (lab == null || !lab.isActive()) continue;
                stats.forwardLabelsProcessed++;
                long stepStart = System.nanoTime();
                boolean withinBound = lab.getTime() <= forwardBound + HALFWAY_EPS;
                if (withinBound) {
                    stats.maxForwardExpandedTime = Math.max(
                            stats.maxForwardExpandedTime, lab.getTime());
                    if (lab.getCurrentNode() != endDepot) {
                        if (lab.getOpen().isEmpty() && !lab.getCompleted().isEmpty()
                                && !isArcForbidden(lab.getCurrentNode(), endDepot)) {
                            Label closed = r.extendForward(lab, endDepot);
                            if (closed != null && addForward(forwardLabels, fwdByNode,
                                    closed, forwardMode, stats)) {
                                fQueue.add(closed);
                            }
                        }
                        for (int requestId = 0; requestId < instance.getNumRequests(); requestId++) {
                            if (!lab.getOpen().get(requestId)
                                    && !lab.getCompleted().get(requestId)) {
                                int pickup = instance.getPickupIndex(requestId);
                                if (!isArcForbidden(lab.getCurrentNode(), pickup)) {
                                    Label next = r.extendForward(lab, pickup);
                                    if (next != null && addForward(forwardLabels, fwdByNode,
                                            next, forwardMode, stats)) {
                                        fQueue.add(next);
                                    }
                                }
                            }
                            if (lab.getOpen().get(requestId)) {
                                int delivery = instance.getDeliveryIndex(requestId);
                                if (!isArcForbidden(lab.getCurrentNode(), delivery)) {
                                    Label next = r.extendForward(lab, delivery);
                                    if (next != null && addForward(forwardLabels, fwdByNode,
                                            next, forwardMode, stats)) {
                                        fQueue.add(next);
                                    }
                                }
                            }
                        }
                    }
                } else {
                    stats.forwardBoundaryLabelsAccepted++;
                }
                double nextBackwardBound = Math.max(backwardBound,
                        Math.min(lab.getTime(), forwardBound));
                if (nextBackwardBound > backwardBound + HALFWAY_EPS) {
                    stats.forwardHalfwayUpdates++;
                }
                backwardBound = nextBackwardBound;
                forwardNanos += System.nanoTime() - stepStart;
            } else {
                stats.backwardDirectionSelections++;
                if (maxLabels > 0 && backwardLabels.size() >= maxLabels) {
                    triggeredLimits.add(PricingTermination.BACKWARD_LABEL_LIMIT);
                    break;
                }
                Label lab = bQueue.poll();
                if (lab == null || !lab.isActive()) continue;
                stats.backwardLabelsProcessed++;
                long stepStart = System.nanoTime();
                boolean withinBound = lab.getTime() > backwardBound + HALFWAY_EPS;
                if (withinBound) {
                    stats.minBackwardExpandedLatestTime = Math.min(
                            stats.minBackwardExpandedLatestTime, lab.getTime());
                    if (lab.getCurrentNode() != startDepot) {
                        if (lab.getOpen().isEmpty() && !lab.getCompleted().isEmpty()
                                && !isArcForbidden(startDepot, lab.getCurrentNode())) {
                            Label closed = r.extendBackward(lab, startDepot);
                            if (closed != null && addBackward(backwardLabels, bwdByNode,
                                    closed, backwardMode, stats)) {
                                bQueue.add(closed);
                            }
                        }
                        for (int requestId = 0; requestId < instance.getNumRequests(); requestId++) {
                            if (!lab.getOpen().get(requestId)
                                    && !lab.getCompleted().get(requestId)) {
                                int delivery = instance.getDeliveryIndex(requestId);
                                if (!isArcForbidden(delivery, lab.getCurrentNode())) {
                                    Label next = r.extendBackward(lab, delivery);
                                    if (next != null && addBackward(backwardLabels, bwdByNode,
                                            next, backwardMode, stats)) {
                                        bQueue.add(next);
                                    }
                                }
                            }
                            if (lab.getOpen().get(requestId)) {
                                int pickup = instance.getPickupIndex(requestId);
                                if (!isArcForbidden(pickup, lab.getCurrentNode())) {
                                    Label next = r.extendBackward(lab, pickup);
                                    if (next != null && addBackward(backwardLabels, bwdByNode,
                                            next, backwardMode, stats)) {
                                        bQueue.add(next);
                                    }
                                }
                            }
                        }
                    }
                } else {
                    stats.backwardBoundaryLabelsAccepted++;
                }
                double nextForwardBound = Math.min(forwardBound,
                        Math.max(lab.getTime(), backwardBound));
                if (nextForwardBound < forwardBound - HALFWAY_EPS) {
                    stats.backwardHalfwayUpdates++;
                }
                forwardBound = nextForwardBound;
                backwardNanos += System.nanoTime() - stepStart;
            }
        }

        stats.forwardTimeMs = forwardNanos / 1_000_000L;
        stats.backwardTimeMs = backwardNanos / 1_000_000L;
        stats.forwardHalfwayBoundary = forwardBound;
        stats.backwardHalfwayBoundary = backwardBound;
        // H_B only increases and H_F only decreases. A forward label stopped at
        // its boundary is therefore above final H_F, while a stopped backward
        // label is at or below final H_B. Any H in [H_B, H_F] is a valid final
        // half-way cut for the paper's forward-candidate merge test.
        stats.halfwayTime = 0.5 * (forwardBound + backwardBound);
        if (forwardBound < backwardBound - 1e-7) {
            triggeredLimits.add(PricingTermination.NUMERICAL_ERROR);
        }
        return finishPricing(fwdByNode, bwdByNode, stats, triggeredLimits,
                strategy, stats.halfwayTime, endDepot);
    }

    private static int purgeInactive(PriorityQueue<Label> queue) {
        int before = queue.size();
        queue.removeIf(label -> !label.isActive());
        return before - queue.size();
    }

    private PricingResult finishPricing(Map<Integer, List<Label>> fwdByNode,
                                        Map<Integer, List<Label>> bwdByNode,
                                        MutablePricingStats stats,
                                        EnumSet<PricingTermination> triggeredLimits,
                                        PricingStrategy strategy,
                                        double halfway,
                                        int endDepot) {
        List<PricingRoute> routes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        final long mergeStart = System.currentTimeMillis();
        final long MERGE_TIME_LIMIT = Long.getLong("pdp.pricing.mergeTimeLimitMs", 8000);
        final long MAX_MERGE_PAIRS = Long.getLong("pdp.pricing.maxMergePairs", 30_000_000L);
        long mergePairs = 0;
        boolean mergeAborted = false;
        for (int u = 0; u < instance.getNumNodes() && !mergeAborted
                && !Thread.currentThread().isInterrupted(); u++) {
            List<Label> fl = fwdByNode.getOrDefault(u, Collections.emptyList());
            List<Label> bl = bwdByNode.getOrDefault(u, Collections.emptyList());
            if (fl.isEmpty() || bl.isEmpty()) continue;

            Map<BitSet, List<Label>> bwdByOpen = new HashMap<>();
            for (Label b : bl) {
                bwdByOpen.computeIfAbsent(b.getOpen(), k -> new ArrayList<>()).add(b);
            }

            for (Label f : fl) {
                if (!isForwardMergeCandidate(f, endDepot, halfway, strategy)) continue;
                stats.forwardMergeCandidates++;
                BitSet reqOpen = requiredBackwardOpen(u, f.getOpen());
                List<Label> candidates = bwdByOpen.get(reqOpen);
                if (candidates == null) continue;
                for (Label b : candidates) {
                    mergePairs++;
                    if (MAX_MERGE_PAIRS > 0 && mergePairs > MAX_MERGE_PAIRS) {
                        triggeredLimits.add(PricingTermination.MERGE_PAIR_LIMIT);
                        mergeAborted = true;
                        break;
                    }
                    if (MERGE_TIME_LIMIT >= 0
                            && System.currentTimeMillis() - mergeStart > MERGE_TIME_LIMIT) {
                        triggeredLimits.add(PricingTermination.MERGE_TIME_LIMIT);
                        mergeAborted = true;
                        break;
                    }
                    if (!compatible(f, b)) continue;
                    if (!satisfiesDurationResource(f, b)) continue;
                    List<Integer> route = mergePaths(f, b);
                    if (!satisfiesMaxRouteDuration(route)) continue;
                    double rc = f.getReducedCost() + b.getReducedCost() + mergeCorrection(f, b);
                    if (rc >= -REDUCED_COST_TOLERANCE) continue;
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
        if (Thread.currentThread().isInterrupted()) {
            triggeredLimits.add(PricingTermination.INTERRUPTED);
        }
        stats.mergePairsChecked = mergePairs;
        stats.mergeTimeMs = System.currentTimeMillis() - mergeStart;
        if (mergeAborted) {
            System.err.printf("  [merge] aborted early: pairs=%d elapsed=%dms%n",
                    mergePairs, System.currentTimeMillis() - mergeStart);
        }
        double bestReducedCost = Double.POSITIVE_INFINITY;
        for (PricingRoute route : routes) {
            bestReducedCost = Math.min(bestReducedCost, route.reducedCost);
        }
        stats.routesFound = routes.size();
        // default cap 500 keeps RMP tractable on large instances; set to 0 for unlimited
        final int MAX_ROUTES = Integer.getInteger("pdp.pricing.maxRoutesPerIter", 500);
        if (MAX_ROUTES > 0 && routes.size() > MAX_ROUTES) {
            routes.sort(Comparator.comparingDouble(pr -> pr.reducedCost));
            routes = new ArrayList<>(routes.subList(0, MAX_ROUTES));
            stats.routeReturnLimitApplied = true;
            triggeredLimits.add(PricingTermination.ROUTE_RETURN_LIMIT);
            System.err.printf("  [pricing] capped routes at %d%n", MAX_ROUTES);
        }
        stats.routesReturned = routes.size();
        return new PricingResult(routes, triggeredLimits, bestReducedCost, stats);
    }

    private static boolean usesStaticHalfway(PricingStrategy strategy) {
        return strategy == PricingStrategy.BIDIRECTIONAL_STATIC
                || strategy == PricingStrategy.BIDIRECTIONAL_STATIC_SW;
    }

    private static boolean usesDynamicHalfway(PricingStrategy strategy) {
        return strategy == PricingStrategy.BIDIRECTIONAL_DYNAMIC
                || strategy == PricingStrategy.BIDIRECTIONAL_DYNAMIC_SW;
    }

    private static Label.DominanceMode forwardDominanceMode(PricingStrategy strategy) {
        return Label.DominanceMode.STRONG;
    }

    private static Label.DominanceMode backwardDominanceMode(PricingStrategy strategy) {
        return strategy == PricingStrategy.BIDIRECTIONAL_STATIC_SW
                || strategy == PricingStrategy.BIDIRECTIONAL_DYNAMIC_SW
                ? Label.DominanceMode.WEAK : Label.DominanceMode.STRONG;
    }

    private boolean shouldPropagateForward(Label label, double halfway,
                                           PricingStrategy strategy) {
        return switch (strategy) {
            case BACKWARD_ONLY -> false;
            case BIDIRECTIONAL_STATIC, BIDIRECTIONAL_STATIC_SW ->
                    label.getTime() <= halfway + HALFWAY_EPS;
            case BIDIRECTIONAL_DYNAMIC, BIDIRECTIONAL_DYNAMIC_SW -> true;
            case BIDIRECTIONAL_FULL, FORWARD_ONLY -> true;
        };
    }

    private boolean shouldPropagateBackward(Label label, double halfway,
                                            PricingStrategy strategy) {
        return switch (strategy) {
            case FORWARD_ONLY -> false;
            case BIDIRECTIONAL_STATIC, BIDIRECTIONAL_STATIC_SW ->
                    label.getTime() > halfway + HALFWAY_EPS;
            case BIDIRECTIONAL_DYNAMIC, BIDIRECTIONAL_DYNAMIC_SW -> true;
            case BIDIRECTIONAL_FULL, BACKWARD_ONLY -> true;
        };
    }

    private boolean isForwardMergeCandidate(Label label, int endDepot, double halfway,
                                            PricingStrategy strategy) {
        return switch (strategy) {
            case FORWARD_ONLY -> label.getCurrentNode() == endDepot;
            case BACKWARD_ONLY -> label.getCurrentNode() == instance.getStartDepotIndex();
            case BIDIRECTIONAL_STATIC, BIDIRECTIONAL_STATIC_SW ->
                    label.getCurrentNode() == endDepot
                    || label.getTime() > halfway + HALFWAY_EPS;
            case BIDIRECTIONAL_DYNAMIC, BIDIRECTIONAL_DYNAMIC_SW ->
                    label.getCurrentNode() == endDepot
                    || label.getTime() > halfway + HALFWAY_EPS;
            case BIDIRECTIONAL_FULL -> true;
        };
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

    private boolean addForward(List<Label> all, Map<Integer, List<Label>> byNode,
                               Label label, Label.DominanceMode dominanceMode,
                               MutablePricingStats stats) {
        stats.forwardLabelsCreated++;
        List<Label> bucket = byNode.computeIfAbsent(label.getCurrentNode(), k -> new ArrayList<>());
        for (Label e : bucket) {
            if (e.dominates(label, dominanceMode, effectiveSrDominanceMode(), cuts)) {
                label.deactivate();
                stats.forwardLabelsRejectedDominated++;
                stats.forwardLabelsDominated++;
                return false;
            }
        }
        for (Iterator<Label> it = bucket.iterator(); it.hasNext();) {
            Label existing = it.next();
            if (label.dominates(existing, dominanceMode, effectiveSrDominanceMode(), cuts)) {
                existing.deactivate();
                it.remove();
                stats.forwardLabelsRetired++;
                stats.forwardLabelsDominated++;
            }
        }
        bucket.add(label);
        all.add(label);
        stats.forwardLabelsAccepted++;
        return true;
    }

    private boolean addBackward(List<Label> all, Map<Integer, List<Label>> byNode,
                                Label label, Label.DominanceMode dominanceMode,
                                MutablePricingStats stats) {
        stats.backwardLabelsCreated++;
        List<Label> bucket = byNode.computeIfAbsent(label.getCurrentNode(), k -> new ArrayList<>());
        for (Label e : bucket) {
            if (e.dominates(label, dominanceMode, effectiveSrDominanceMode(), cuts)) {
                label.deactivate();
                stats.backwardLabelsRejectedDominated++;
                stats.backwardLabelsDominated++;
                return false;
            }
        }
        for (Iterator<Label> it = bucket.iterator(); it.hasNext();) {
            Label existing = it.next();
            if (label.dominates(existing, dominanceMode, effectiveSrDominanceMode(), cuts)) {
                existing.deactivate();
                it.remove();
                stats.backwardLabelsRetired++;
                stats.backwardLabelsDominated++;
            }
        }
        bucket.add(label);
        all.add(label);
        stats.backwardLabelsAccepted++;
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

    private boolean satisfiesMaxRouteDuration(List<Integer> route) {
        double maxDuration = instance.getMaxRouteDuration();
        if (maxDuration <= 1e-9) return true;

        double startTime = instance.getStartDepot().getReadyTime();
        double time = startTime;
        for (int i = 1; i < route.size(); i++) {
            Node previous = instance.getNode(route.get(i - 1));
            Node current = instance.getNode(route.get(i));
            time = Math.max(time, previous.getReadyTime()) + previous.getServiceTime()
                    + instance.getTravelTime(route.get(i - 1), route.get(i));
            time = Math.max(time, current.getReadyTime());
        }
        return time - startTime <= maxDuration + 1e-9;
    }

    private boolean satisfiesDurationResource(Label forward, Label backward) {
        if (!backward.isDurationResourceActive()) return true;
        double endTime = Math.max(
                forward.getTime() + backward.getSuffixTransitTime(),
                backward.getSuffixReadyFloor());
        return endTime - instance.getStartDepot().getReadyTime()
                <= instance.getMaxRouteDuration() + 1e-9;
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
        corr += ref.mergeRepairCorrection(f.getVertexIds(), b.getVertexIds());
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
        double direct = (phaseOneMode ? 0.0 : cost) - fleetDual;
        for (int r : served) {
            if (r >= 0 && r < requestDuals.length) direct -= requestDuals[r];
        }
        for (SubsetRowCut cut : cuts) {
            direct += cut.getReducedCostContribution(served);
        }
        for (CutManager.RobustRow row : robustRows) {
            direct += row.getReducedCostContribution(route);
        }
        for (int b = 0; b < branchingRules.size() && b < branchingDuals.length; b++) {
            direct -= branchingDuals[b]
                    * branchingRules.get(b).getRouteCoefficient(route, instance);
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
                // ARC_FORCE is an aggregate master row. Its dual is additive;
                // routes without the arc remain valid columns with coefficient 0.
                case ARC_FORCE:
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
