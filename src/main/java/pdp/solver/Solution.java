package pdp.solver;

import pdp.data.*;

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
                currentRmpObjective, lowerBound,
                "NOT_APPLICABLE", 0, 0, 0, 0, 0, 0, lowerBound,
                "LP-only result");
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
        sb.append(String.format("Total Columns: %d%n", totalColumns));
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
        sb.append("\nRoutes:\n");
        for (PdpTour tour : tours) {
            sb.append("  ").append(tour).append("\n");
        }
        sb.append("============================================");
        return sb.toString();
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
