package pdp.solver;

import pdp.branching.BranchAndPrice;
import pdp.colgen.ColumnGenerationSolver;
import pdp.cuts.CutManager;
import pdp.data.*;
import pdp.labeling.BidirectionalLabelingSolver;

import java.util.*;

/**
 * A PDPTW solution containing a set of vehicle tours.
 * Extended to track Branch-and-Price and cut statistics.
 */
public class Solution {
    public enum SolveStatus {
        LP_OPTIMAL_HEURISTIC,
        INCOMPLETE_CG_HEURISTIC,
        BRANCH_AND_PRICE_OPTIMAL,
        INCOMPLETE_BRANCH_AND_PRICE,
        UNKNOWN
    }

    private final PDPTWInstance instance;
    private final List<PdpTour> tours;
    private final double totalCost;
    private final int numVehicles;
    private final int columnGenIterations;
    private final int totalColumns;
    private final int numCuts;
    private final int branchNodesExplored;
    private final double solveTime;
    private final SolveStatus solveStatus;
    private final double currentRmpObjective;
    private final double lowerBound;
    private final boolean lowerBoundProven;
    private final String treeStatus;
    private final int openNodes;
    private final int prunedByBound;
    private final int prunedByInfeasibility;
    private final int exactNodes;
    private final int limitedNodes;
    private final int infeasibleNodes;
    private final double globalLowerBound;
    private final String terminationReason;
    private final List<ExperimentStatsRow> experimentStats;

    public Solution(PDPTWInstance instance, List<PdpTour> tours,
                    double totalCost, int numVehicles,
                    int columnGenIterations, int totalColumns,
                    double solveTime) {
        this(instance, tours, totalCost, numVehicles,
                columnGenIterations, totalColumns, solveTime, 0, 0,
                SolveStatus.UNKNOWN, Double.NaN, Double.NaN);
    }

    public Solution(PDPTWInstance instance, List<PdpTour> tours,
                    double totalCost, int numVehicles,
                    int columnGenIterations, int totalColumns,
                    double solveTime,
                    int numCuts, int branchNodesExplored) {
        this(instance, tours, totalCost, numVehicles,
                columnGenIterations, totalColumns, solveTime,
                numCuts, branchNodesExplored,
                SolveStatus.UNKNOWN, Double.NaN, Double.NaN);
    }

    /**
     * Full result constructor including Branch-and-Price tree metadata.
     * The existing constructors remain the compatibility path for LP-only
     * callers and report a non-applicable tree status.
     */
    public Solution(PDPTWInstance instance, List<PdpTour> tours,
                    double totalCost, int numVehicles,
                    int columnGenIterations, int totalColumns,
                    double solveTime,
                    int numCuts, int branchNodesExplored,
                    SolveStatus solveStatus, double currentRmpObjective,
                    double lowerBound) {
        this(instance, tours, totalCost, numVehicles,
                columnGenIterations, totalColumns, solveTime,
                numCuts, branchNodesExplored, solveStatus,
                currentRmpObjective, lowerBound, Collections.emptyList());
    }

    public Solution(PDPTWInstance instance, List<PdpTour> tours,
                    double totalCost, int numVehicles,
                    int columnGenIterations, int totalColumns,
                    double solveTime,
                    int numCuts, int branchNodesExplored,
                    SolveStatus solveStatus, double currentRmpObjective,
                    double lowerBound, List<ExperimentStatsRow> experimentStats) {
        this(instance, tours, totalCost, numVehicles,
                columnGenIterations, totalColumns, solveTime,
                numCuts, branchNodesExplored, solveStatus,
                currentRmpObjective, lowerBound,
                "NOT_APPLICABLE", 0, 0, 0, 0, 0, 0, lowerBound,
                "LP-only result", experimentStats);
    }

    public Solution(PDPTWInstance instance, List<PdpTour> tours,
                    double totalCost, int numVehicles,
                    int columnGenIterations, int totalColumns,
                    double solveTime,
                    int numCuts, int branchNodesExplored,
                    SolveStatus solveStatus, double currentRmpObjective,
                    double lowerBound, String treeStatus, int openNodes,
                    int prunedByBound, int prunedByInfeasibility,
                    int exactNodes, int limitedNodes, int infeasibleNodes,
                    double globalLowerBound, String terminationReason) {
        this(instance, tours, totalCost, numVehicles,
                columnGenIterations, totalColumns, solveTime,
                numCuts, branchNodesExplored, solveStatus, currentRmpObjective,
                lowerBound, treeStatus, openNodes, prunedByBound,
                prunedByInfeasibility, exactNodes, limitedNodes, infeasibleNodes,
                globalLowerBound, terminationReason, Collections.emptyList());
    }

    public Solution(PDPTWInstance instance, List<PdpTour> tours,
                    double totalCost, int numVehicles,
                    int columnGenIterations, int totalColumns,
                    double solveTime,
                    int numCuts, int branchNodesExplored,
                    SolveStatus solveStatus, double currentRmpObjective,
                    double lowerBound, String treeStatus, int openNodes,
                    int prunedByBound, int prunedByInfeasibility,
                    int exactNodes, int limitedNodes, int infeasibleNodes,
                    double globalLowerBound, String terminationReason,
                    List<ExperimentStatsRow> experimentStats) {
        this.instance = instance;
        this.tours = new ArrayList<>(tours);
        this.totalCost = totalCost;
        this.numVehicles = numVehicles;
        this.columnGenIterations = columnGenIterations;
        this.totalColumns = totalColumns;
        this.solveTime = solveTime;
        this.numCuts = numCuts;
        this.branchNodesExplored = branchNodesExplored;
        this.solveStatus = solveStatus != null ? solveStatus : SolveStatus.UNKNOWN;
        this.currentRmpObjective = currentRmpObjective;
        this.lowerBoundProven = Double.isFinite(lowerBound);
        this.lowerBound = this.lowerBoundProven ? lowerBound : Double.NaN;
        this.treeStatus = treeStatus != null ? treeStatus : "UNKNOWN";
        this.openNodes = Math.max(0, openNodes);
        this.prunedByBound = Math.max(0, prunedByBound);
        this.prunedByInfeasibility = Math.max(0, prunedByInfeasibility);
        this.exactNodes = Math.max(0, exactNodes);
        this.limitedNodes = Math.max(0, limitedNodes);
        this.infeasibleNodes = Math.max(0, infeasibleNodes);
        this.globalLowerBound = Double.isFinite(globalLowerBound)
                ? globalLowerBound : Double.NaN;
        this.terminationReason = terminationReason != null
                ? terminationReason : "unspecified";
        this.experimentStats = Collections.unmodifiableList(new ArrayList<>(
                experimentStats == null ? Collections.emptyList() : experimentStats));
    }

    // === Getters ===

    public List<PdpTour> getTours() { return tours; }
    public double getTotalCost() { return totalCost; }
    public int getNumVehicles() { return numVehicles; }
    public double getSolveTime() { return solveTime; }
    public int getNumCuts() { return numCuts; }
    public int getBranchNodesExplored() { return branchNodesExplored; }
    public SolveStatus getSolveStatus() { return solveStatus; }
    public double getCurrentRmpObjective() { return currentRmpObjective; }
    public double getLowerBound() { return lowerBound; }
    public boolean isLowerBoundProven() { return lowerBoundProven; }
    public String getTreeStatus() { return treeStatus; }
    public int getOpenNodes() { return openNodes; }
    public int getPrunedByBound() { return prunedByBound; }
    public int getPrunedByInfeasibility() { return prunedByInfeasibility; }
    public int getExactNodes() { return exactNodes; }
    public int getLimitedNodes() { return limitedNodes; }
    public int getInfeasibleNodes() { return infeasibleNodes; }
    public double getGlobalLowerBound() { return globalLowerBound; }
    public String getTerminationReason() { return terminationReason; }
    public List<ExperimentStatsRow> getExperimentStats() { return experimentStats; }

    public double getRelativeGap() {
        if (!lowerBoundProven || !Double.isFinite(totalCost) || totalCost <= 0.0) {
            return Double.NaN;
        }
        return Math.max(0.0, (totalCost - lowerBound) / totalCost);
    }

    /**
     * Check if the solution covers all requests exactly once (each request's
     * pickup and delivery appear exactly once in the whole solution).
     */
    public boolean isFeasible() {
        if (tours.size() > instance.getNumVehicles()) return false;

        Set<Integer> pickups = new HashSet<>();
        Set<Integer> deliveries = new HashSet<>();
        for (PdpTour tour : tours) {
            if (!RouteChecker.isRouteFeasible(instance, tour.getNodeSequence())) return false;
            for (int node : tour.getNodeSequence()) {
                if (node <= 0 || node >= instance.getNumNodes() - 1) continue;
                if (!instance.isPickup(node) && !instance.isDelivery(node)) continue;
                int reqId = instance.getRequestId(node);
                if (instance.isPickup(node)) {
                    if (!pickups.add(reqId)) return false;   // duplicate pickup
                } else {
                    if (!deliveries.add(reqId)) return false; // duplicate delivery
                }
            }
        }
        Set<Integer> served = new HashSet<>(pickups);
        served.retainAll(deliveries);
        return served.size() == instance.getNumRequests();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("============================================\n");
        sb.append("PDPTW SOLUTION\n");
        sb.append("============================================\n");
        sb.append(String.format("Instance: %s%n", instance.getName()));
        sb.append(String.format("Requests: %d%n", instance.getNumRequests()));
        sb.append(String.format("Solve Status: %s%n", solveStatus));
        sb.append(String.format("Heuristic/Incumbent Cost: %.4f%n", totalCost));
        if (Double.isFinite(currentRmpObjective)) {
            sb.append(String.format("Current RMP Objective: %.4f%n", currentRmpObjective));
        } else {
            sb.append("Current RMP Objective: unavailable\n");
        }
        if (lowerBoundProven) {
            sb.append(String.format("Proven LP Lower Bound: %.4f%n", lowerBound));
            sb.append(String.format("Incumbent Gap: %.4f%%%n", 100.0 * getRelativeGap()));
        } else {
            sb.append("Proven LP Lower Bound: unavailable\n");
        }
        sb.append(String.format("Vehicles Used: %d / %d%n", numVehicles, instance.getNumVehicles()));
        sb.append(String.format("CG Iterations: %d%n", columnGenIterations));
        sb.append(String.format("Peak Column Pool: %d%n", totalColumns));
        sb.append(String.format("SR Cuts Added: %d%n", numCuts));
        sb.append(String.format("B&B Nodes Explored: %d%n", branchNodesExplored));
        sb.append(String.format("Tree Status: %s%n", treeStatus));
        sb.append(String.format("Open Nodes: %d%n", openNodes));
        sb.append(String.format("Pruned By Bound: %d%n", prunedByBound));
        sb.append(String.format("Pruned By Infeasibility: %d%n", prunedByInfeasibility));
        sb.append(String.format("Exact Nodes: %d%n", exactNodes));
        sb.append(String.format("Limited Nodes: %d%n", limitedNodes));
        sb.append(String.format("Infeasible Nodes: %d%n", infeasibleNodes));
        if (Double.isFinite(globalLowerBound)) {
            sb.append(String.format("Global Lower Bound: %.4f%n", globalLowerBound));
        } else {
            sb.append("Global Lower Bound: unavailable\n");
        }
        sb.append(String.format("Termination Reason: %s%n", terminationReason));
        sb.append(String.format("Solve Time: %.2f s%n", solveTime));
        sb.append(String.format("Feasible: %b%n", isFeasible()));
        if (!experimentStats.isEmpty()) {
            sb.append("\n");
            for (ExperimentStatsRow row : experimentStats) {
                sb.append(row.toPaperStatsLine()).append("\n");
                sb.append(row.toPaperHeuristicStatsLine()).append("\n");
            }
        }
        sb.append("\nRoutes:\n");
        for (PdpTour tour : tours) {
            sb.append("  ").append(tour).append("\n");
        }
        sb.append("============================================");
        return sb.toString();
    }

    /** Fixed-schema experiment row for paper-style node and tree reporting. */
    public static final class ExperimentStatsRow {
        private final String scope;
        private final String instanceName;
        private final Integer nodeId;
        private final Integer depth;
        private final String treeStatus;
        private final String nodeStatus;
        private final String cgStatus;
        private final int cgIterations;
        private final int peakColumnPool;
        private final String pricingTermination;
        private final Boolean exhaustive;
        private final double maxBaseArtificialMass;
        private final double maxRobustArtificialMass;
        private final double maxBranchArtificialMass;
        private final double maxArtificialMass;
        private final double rmpObjective;
        private final double incumbentObjective;
        private final double lowerBound;
        private final double elapsedSeconds;
        private final int activeRciRows;
        private final int activeTwoPathRows;
        private final int activeOtherRobustRows;
        private final int activeBranchRows;
        private final ColumnGenerationSolver.PricingAggregate aggregate;

        private ExperimentStatsRow(
                String scope, String instanceName, Integer nodeId, Integer depth,
                String treeStatus, String nodeStatus, String cgStatus,
                int cgIterations, int peakColumnPool,
                String pricingTermination, Boolean exhaustive,
                double maxBaseArtificialMass,
                double maxRobustArtificialMass,
                double maxBranchArtificialMass,
                double maxArtificialMass,
                double rmpObjective, double incumbentObjective,
                double lowerBound, double elapsedSeconds,
                int activeRciRows, int activeTwoPathRows,
                int activeOtherRobustRows, int activeBranchRows,
                ColumnGenerationSolver.PricingAggregate aggregate) {
            this.scope = scope;
            this.instanceName = instanceName;
            this.nodeId = nodeId;
            this.depth = depth;
            this.treeStatus = treeStatus;
            this.nodeStatus = nodeStatus;
            this.cgStatus = cgStatus;
            this.cgIterations = Math.max(0, cgIterations);
            this.peakColumnPool = Math.max(0, peakColumnPool);
            this.pricingTermination = pricingTermination;
            this.exhaustive = exhaustive;
            this.maxBaseArtificialMass = maxBaseArtificialMass;
            this.maxRobustArtificialMass = maxRobustArtificialMass;
            this.maxBranchArtificialMass = maxBranchArtificialMass;
            this.maxArtificialMass = maxArtificialMass;
            this.rmpObjective = rmpObjective;
            this.incumbentObjective = incumbentObjective;
            this.lowerBound = lowerBound;
            this.elapsedSeconds = elapsedSeconds;
            this.activeRciRows = Math.max(0, activeRciRows);
            this.activeTwoPathRows = Math.max(0, activeTwoPathRows);
            this.activeOtherRobustRows = Math.max(0, activeOtherRobustRows);
            this.activeBranchRows = Math.max(0, activeBranchRows);
            this.aggregate = aggregate == null
                    ? ColumnGenerationSolver.PricingAggregate.empty() : aggregate;
        }

        public static ExperimentStatsRow fromCgNode(
                String instanceName, ColumnGenerationSolver.CGResult result) {
            int[] robustFamilies = robustFamilyCounts(result.getActiveRobustRows());
            BidirectionalLabelingSolver.PricingResult last =
                    result.hasCurrentRmpSolution()
                            ? result.getLastPricingResult() : null;
            return new ExperimentStatsRow(
                    "node", instanceName, 0, 0,
                    "NOT_APPLICABLE", "LP_ONLY", result.getStatus().name(),
                    result.getIterations(), result.getColumns().size(),
                    last == null ? null : last.getTermination().name(),
                    last == null ? null : last.isExhaustive(),
                    result.getPositiveArtificialMass(),
                    result.getPositiveRobustArtificialMass(),
                    result.getPositiveBranchArtificialMass(),
                    result.getPositiveArtificialMass()
                        + result.getPositiveRobustArtificialMass()
                        + result.getPositiveBranchArtificialMass(),
                    result.getObjectiveValue(), Double.NaN,
                    result.isLowerBoundProven() ? result.getLowerBoundValue() : Double.NaN,
                    result.getSolveTime(), robustFamilies[0], robustFamilies[1],
                    robustFamilies[2], result.getActiveBranchingRules().size(),
                    result.getPricingAggregate());
        }

        public static ExperimentStatsRow fromCgTree(
                String instanceName, ColumnGenerationSolver.CGResult result,
                double incumbentObjective, double elapsedSeconds) {
            int[] robustFamilies = robustFamilyCounts(result.getActiveRobustRows());
            return new ExperimentStatsRow(
                    "tree", instanceName, null, null,
                    "NOT_APPLICABLE", null, null,
                    result.getIterations(), result.getColumns().size(),
                    null, aggregateExhaustive(result.getPricingAggregate()),
                    result.getPositiveArtificialMass(),
                    result.getPositiveRobustArtificialMass(),
                    result.getPositiveBranchArtificialMass(),
                    result.getPositiveArtificialMass()
                        + result.getPositiveRobustArtificialMass()
                        + result.getPositiveBranchArtificialMass(),
                    result.getObjectiveValue(), incumbentObjective,
                    result.isLowerBoundProven() ? result.getLowerBoundValue() : Double.NaN,
                    elapsedSeconds, robustFamilies[0], robustFamilies[1],
                    robustFamilies[2], result.getActiveBranchingRules().size(),
                    result.getPricingAggregate());
        }

        public static ExperimentStatsRow fromBranchNode(
                String instanceName, String treeStatus,
                BranchAndPrice.NodeRunStats node) {
            return new ExperimentStatsRow(
                    "node", instanceName, node.nodeId(), node.depth(),
                    treeStatus, node.nodeStatus(), node.cgStatus().name(),
                    node.iterations(), node.columnPoolSize(),
                    node.finalPricingTermination(), node.finalPricingExhaustive(),
                    node.positiveArtificialMass(),
                    node.positiveRobustArtificialMass(),
                    node.positiveBranchArtificialMass(),
                    node.positiveArtificialMass()
                        + node.positiveRobustArtificialMass()
                        + node.positiveBranchArtificialMass(),
                    node.objectiveValue(), Double.NaN,
                    node.lowerBoundProven() ? node.lowerBoundValue() : Double.NaN,
                    node.solveTime(), node.activeRciRows(), node.activeTwoPathRows(),
                    node.activeOtherRobustRows(), node.activeBranchRows(),
                    node.pricingAggregate());
        }

        public static ExperimentStatsRow fromBranchTree(
                String instanceName, BranchAndPrice.BranchAndPriceResult result) {
            double baseMass = 0.0;
            double robustMass = 0.0;
            double branchMass = 0.0;
            double totalMass = 0.0;
            for (BranchAndPrice.NodeRunStats node : result.getNodeRuns()) {
                baseMass = Math.max(baseMass, node.positiveArtificialMass());
                robustMass = Math.max(robustMass, node.positiveRobustArtificialMass());
                branchMass = Math.max(branchMass, node.positiveBranchArtificialMass());
                totalMass = Math.max(totalMass,
                        node.positiveArtificialMass()
                        + node.positiveRobustArtificialMass()
                        + node.positiveBranchArtificialMass());
            }
            return new ExperimentStatsRow(
                    "tree", instanceName, null, null,
                    result.getTreeStatus().name(), null, null,
                    result.getCgIterations(), result.getPeakColumnPool(),
                    null, aggregateExhaustive(result.getPricingAggregate()),
                    baseMass, robustMass, branchMass, totalMass,
                    Double.isFinite(result.getCurrentRmpObjective())
                            ? result.getCurrentRmpObjective() : Double.NaN,
                    result.getObjectiveValue(),
                    Double.isFinite(result.getGlobalLowerBound())
                            ? result.getGlobalLowerBound() : Double.NaN,
                    result.getSolveTime(), result.getPeakActiveRciRows(),
                    result.getPeakActiveTwoPathRows(),
                    result.getPeakActiveOtherRobustRows(),
                    result.getPeakActiveBranchRows(), result.getPricingAggregate());
        }

        public String getScope() { return scope; }
        public Integer getNodeId() { return nodeId; }
        public Integer getDepth() { return depth; }
        public int getPeakColumnPool() { return peakColumnPool; }
        public ColumnGenerationSolver.PricingAggregate getPricingAggregate() {
            return aggregate;
        }

        public String toPaperStatsLine() {
            StringBuilder sb = new StringBuilder("PAPER_STATS");
            append(sb, "schemaVersion", "1");
            append(sb, "scope", scope);
            append(sb, "instance", instanceName);
            append(sb, "nodeId", nodeId);
            append(sb, "depth", depth);
            append(sb, "strategy", aggregate.getPricingStrategy());
            append(sb, "forwardDominance", aggregate.getForwardDominanceMode());
            append(sb, "backwardDominance", aggregate.getBackwardDominanceMode());
            append(sb, "srDominance", aggregate.getSrDominanceMode());
            append(sb, "cutsEnabled", aggregate.isCutsEnabled());
            append(sb, "ngEffective", aggregate.isNgEffective());
            append(sb, "treeStatus", treeStatus);
            append(sb, "nodeStatus", nodeStatus);
            append(sb, "cgStatus", cgStatus);
            append(sb, "cgIterations", cgIterations);
            append(sb, "pricingCalls", aggregate.getPricingCalls());
            append(sb, "phaseOneCalls", aggregate.getPhaseOneCalls());
            append(sb, "phaseTwoCalls", aggregate.getPhaseTwoCalls());
            append(sb, "exhaustiveCalls", aggregate.getExhaustiveCalls());
            append(sb, "limitedCalls", aggregate.getLimitedCalls());
            append(sb, "pricingTermination", pricingTermination);
            append(sb, "primaryTerminationCounts",
                    formatBuckets(aggregate.getPrimaryTerminationCounts()));
            append(sb, "triggeredLimitCounts",
                    formatBuckets(aggregate.getTriggeredLimitCounts()));
            append(sb, "generatedColumns", aggregate.getGeneratedColumns());
            append(sb, "duplicateColumns", aggregate.getDuplicateColumns());
            append(sb, "peakColumnPool", peakColumnPool);
            append(sb, "labelsCreated", aggregate.getLabelsCreated());
            append(sb, "forwardLabelsCreated", aggregate.getForwardLabelsCreated());
            append(sb, "backwardLabelsCreated", aggregate.getBackwardLabelsCreated());
            append(sb, "labelsProcessed", aggregate.getLabelsProcessed());
            append(sb, "forwardLabelsProcessed", aggregate.getForwardLabelsProcessed());
            append(sb, "backwardLabelsProcessed", aggregate.getBackwardLabelsProcessed());
            append(sb, "labelsDominated", aggregate.getLabelsDominated());
            append(sb, "forwardLabelsDominated", aggregate.getForwardLabelsDominated());
            append(sb, "backwardLabelsDominated", aggregate.getBackwardLabelsDominated());
            append(sb, "labelsRejected", aggregate.getLabelsRejected());
            append(sb, "labelsRetired", aggregate.getLabelsRetired());
            append(sb, "inactiveLabelsSkipped", aggregate.getInactiveLabelsSkipped());
            append(sb, "mergePairsChecked", aggregate.getMergePairsChecked());
            append(sb, "forwardTimeMs", aggregate.getForwardTimeMs());
            append(sb, "backwardTimeMs", aggregate.getBackwardTimeMs());
            append(sb, "mergeTimeMs", aggregate.getMergeTimeMs());
            append(sb, "pricingTimeMs", aggregate.getPricingTimeMs());
            append(sb, "negativeRoutes", aggregate.getNegativeRoutesFound());
            append(sb, "routesReturned", aggregate.getRoutesReturned());
            append(sb, "srRowsAdded", aggregate.getSrRowsAdded());
            append(sb, "robustRowsAdded",
                    aggregate.getRciRowsAdded() + aggregate.getTwoPathRowsAdded());
            append(sb, "rciRowsAdded", aggregate.getRciRowsAdded());
            append(sb, "twoPathRowsAdded", aggregate.getTwoPathRowsAdded());
            append(sb, "activeSrRows", aggregate.getActiveSrRows());
            append(sb, "activeRobustRows", aggregate.getActiveRobustRows());
            append(sb, "activeRciRows", activeRciRows);
            append(sb, "activeTwoPathRows", activeTwoPathRows);
            append(sb, "activeOtherRobustRows", activeOtherRobustRows);
            append(sb, "activeBranchRows", activeBranchRows);
            append(sb, "exhaustive", exhaustive);
            append(sb, "maxBaseArtificialMass", maxBaseArtificialMass);
            append(sb, "maxRobustArtificialMass", maxRobustArtificialMass);
            append(sb, "maxBranchArtificialMass", maxBranchArtificialMass);
            append(sb, "maxArtificialMass", maxArtificialMass);
            append(sb, "rmpObjective", rmpObjective);
            append(sb, "incumbentObjective", incumbentObjective);
            append(sb, "lowerBound", lowerBound);
            append(sb, "elapsedSeconds", elapsedSeconds);
            return sb.toString();
        }

        /** Independent fixed-schema counters for heuristic arc-reduced pricing. */
        public String toPaperHeuristicStatsLine() {
            StringBuilder sb = new StringBuilder("PAPER_HEURISTIC_STATS");
            append(sb, "schemaVersion", "2");
            append(sb, "scope", scope);
            append(sb, "instance", instanceName);
            append(sb, "nodeId", nodeId);
            append(sb, "depth", depth);
            append(sb, "enabled", Boolean.parseBoolean(
                    System.getProperty("pdp.pricing.heuristic.enabled", "false")));
            append(sb, "arcLimit", Integer.getInteger(
                    "pdp.pricing.heuristic.maxArcsPerNode", 8));
            append(sb, "forwardDominance",
                    aggregate.getHeuristicForwardDominanceMode());
            append(sb, "backwardDominance",
                    aggregate.getHeuristicBackwardDominanceMode());
            append(sb, "srDominance", aggregate.getHeuristicSrDominanceMode());
            append(sb, "pricingCalls", aggregate.getHeuristicPricingCalls());
            append(sb, "exhaustiveCalls", aggregate.getHeuristicExhaustiveCalls());
            append(sb, "nonExhaustiveCalls", aggregate.getHeuristicLimitedCalls());
            append(sb, "primaryTerminationCounts",
                    formatBuckets(aggregate.getHeuristicPrimaryTerminationCounts()));
            append(sb, "triggeredLimitCounts",
                    formatBuckets(aggregate.getHeuristicTriggeredLimitCounts()));
            append(sb, "generatedColumns", aggregate.getHeuristicGeneratedColumns());
            append(sb, "duplicateColumns", aggregate.getHeuristicDuplicateColumns());
            append(sb, "negativeRoutes", aggregate.getHeuristicNegativeRoutesFound());
            append(sb, "routesReturned", aggregate.getHeuristicRoutesReturned());
            append(sb, "labelsCreated", aggregate.getHeuristicLabelsCreated());
            append(sb, "forwardLabelsCreated",
                    aggregate.getHeuristicForwardLabelsCreated());
            append(sb, "backwardLabelsCreated",
                    aggregate.getHeuristicBackwardLabelsCreated());
            append(sb, "labelsProcessed", aggregate.getHeuristicLabelsProcessed());
            append(sb, "forwardLabelsProcessed",
                    aggregate.getHeuristicForwardLabelsProcessed());
            append(sb, "backwardLabelsProcessed",
                    aggregate.getHeuristicBackwardLabelsProcessed());
            append(sb, "labelsDominated", aggregate.getHeuristicLabelsDominated());
            append(sb, "forwardLabelsDominated",
                    aggregate.getHeuristicForwardLabelsDominated());
            append(sb, "backwardLabelsDominated",
                    aggregate.getHeuristicBackwardLabelsDominated());
            append(sb, "mergePairsChecked", aggregate.getHeuristicMergePairsChecked());
            append(sb, "forwardTimeMs", aggregate.getHeuristicForwardTimeMs());
            append(sb, "backwardTimeMs", aggregate.getHeuristicBackwardTimeMs());
            append(sb, "mergeTimeMs", aggregate.getHeuristicMergeTimeMs());
            append(sb, "pricingTimeMs", aggregate.getHeuristicPricingTimeMs());
            append(sb, "forwardCandidateArcs",
                    aggregate.getHeuristicForwardCandidateArcs());
            append(sb, "forwardRetainedArcs",
                    aggregate.getHeuristicForwardRetainedArcs());
            append(sb, "backwardCandidateArcs",
                    aggregate.getHeuristicBackwardCandidateArcs());
            append(sb, "backwardRetainedArcs",
                    aggregate.getHeuristicBackwardRetainedArcs());
            append(sb, "forwardMaskRejected",
                    aggregate.getHeuristicForwardMaskRejected());
            append(sb, "backwardMaskRejected",
                    aggregate.getHeuristicBackwardMaskRejected());
            return sb.toString();
        }

        private static int[] robustFamilyCounts(List<CutManager.RobustRow> rows) {
            int rci = 0;
            int twoPath = 0;
            for (CutManager.RobustRow row : rows) {
                String family = row.getFamily() == null
                        ? "" : row.getFamily().toUpperCase(Locale.ROOT);
                if (family.startsWith("RCI")) rci++;
                else if (family.startsWith("2PATH")) twoPath++;
            }
            return new int[] { rci, twoPath, rows.size() - rci - twoPath };
        }

        private static Boolean aggregateExhaustive(
                ColumnGenerationSolver.PricingAggregate aggregate) {
            if (aggregate == null || aggregate.getPricingCalls() == 0) return null;
            return aggregate.getLimitedCalls() == 0
                    && aggregate.getExhaustiveCalls() == aggregate.getPricingCalls();
        }

        private static String formatBuckets(
                Map<BidirectionalLabelingSolver.PricingTermination, Integer> buckets) {
            StringJoiner joiner = new StringJoiner("|");
            for (BidirectionalLabelingSolver.PricingTermination termination
                    : BidirectionalLabelingSolver.PricingTermination.values()) {
                int count = buckets.getOrDefault(termination, 0);
                if (count > 0) joiner.add(termination.name() + "=" + count);
            }
            return joiner.length() == 0 ? "NONE" : joiner.toString();
        }

        private static void append(StringBuilder sb, String key, Object value) {
            String text;
            if (value == null) {
                text = "NA";
            } else if (value instanceof Double number) {
                text = Double.isFinite(number)
                        ? String.format(Locale.ROOT, "%.9g", number) : "NA";
            } else if (value instanceof Float number) {
                text = Float.isFinite(number)
                        ? String.format(Locale.ROOT, "%.9g", number) : "NA";
            } else {
                text = value.toString();
            }
            sb.append(',').append(csvEscape(key + "=" + text));
        }

        private static String csvEscape(String value) {
            if (value.indexOf(',') < 0 && value.indexOf('"') < 0
                    && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
                return value;
            }
            return '"' + value.replace("\"", "\"\"") + '"';
        }
    }

    /**
     * A single vehicle tour in the solution.
     */
    public static class PdpTour {
        private final int vehicleId;
        private final List<Integer> nodeSequence;
        private final double cost;
        private final double load;

        public PdpTour(int vehicleId, List<Integer> nodeSequence, double cost, double load) {
            this.vehicleId = vehicleId;
            this.nodeSequence = new ArrayList<>(nodeSequence);
            this.cost = cost;
            this.load = load;
        }

        public int getVehicleId() { return vehicleId; }
        public List<Integer> getNodeSequence() { return nodeSequence; }
        public double getCost() { return cost; }
        public double getLoad() { return load; }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("V%d: [", vehicleId));
            for (int i = 0; i < nodeSequence.size(); i++) {
                if (i > 0) sb.append(" -> ");
                sb.append(nodeSequence.get(i));
            }
            sb.append(String.format("]  cost=%.2f  load=%.1f", cost, load));
            return sb.toString();
        }
    }
}
