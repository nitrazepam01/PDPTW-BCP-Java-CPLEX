package pdp.branching;

import pdp.colgen.*;
import pdp.cuts.*;
import pdp.data.*;

import java.util.*;

/**
 * Branch-and-Price framework for PDPTW.
 * Combines column generation (pricing) with branch-and-bound for integer solutions.
 *
 * Implements the hierarchical branching strategy from Section 2.4 of
 * Gschwind et al. (2018):
 * - Branching on the number of vehicles (forced integrality of Σ θ_k)
 * - Branching on the outflow of a vertex subset once vehicle count is integer
 *
 * The tree is explored using best-bound-first search.
 */
public class BranchAndPrice {

    private enum NodeProcessStatus {
        PROVEN,
        INFEASIBLE,
        INCOMPLETE
    }

    private final PDPTWInstance instance;
    private final CutManager cutManager;
    private final int maxNodes;
    private final double timeLimit;

    // Best integer solution found
    private double bestIntegerObjective;
    private List<Column> bestIntegerColumns;

    // Node counter
    private int nextNodeId;
    private int exploredNodes;

    // Active (open) nodes in the branch-and-bound tree
    private final PriorityQueue<BranchNode> openNodes;

    // Configuration flags
    private boolean enableCuts;
    private boolean enableRobustCuts;
    private boolean useNGRoutes;
    private int ngKSize;

    public BranchAndPrice(PDPTWInstance instance, CutManager cutManager,
                          int maxNodes, double timeLimit) {
        this.instance = instance;
        this.cutManager = cutManager;
        this.maxNodes = maxNodes;
        this.timeLimit = timeLimit;
        this.bestIntegerObjective = Double.MAX_VALUE;
        this.bestIntegerColumns = new ArrayList<>();
        this.nextNodeId = 0;
        this.exploredNodes = 0;
        // Open nodes sorted by LP bound (best-first search)
        this.openNodes = new PriorityQueue<>(
                (a, b) -> Double.compare(a.getLpObjective(), b.getLpObjective()));
        this.enableCuts = true;
        this.enableRobustCuts = false;
        this.useNGRoutes = true; // NG relaxation (Section 4.1) for tractability
        this.ngKSize = 6;
    }

    public void setEnableCuts(boolean val) { this.enableCuts = val; }
    public void setEnableRobustCuts(boolean val) { this.enableRobustCuts = val; }
    public void setUseNGRoutes(boolean val) { this.useNGRoutes = val; }
    public void setNgKSize(int k) { this.ngKSize = k; }

    /**
     * Solve the PDPTW to integer optimality using branch-and-price.
     */
    public BranchAndPriceResult solve() {
        long startTime = System.currentTimeMillis();
        System.out.println("==============================================");
        System.out.println("Branch-and-Price Solver");
        System.out.println("==============================================");

        // === Root node ===
        BranchNode rootNode = new BranchNode(nextNodeId++, 0, null);
        System.out.println("\n--- Root Node ---");
        NodeProcessStatus rootStatus = processNode(rootNode);

        if (rootStatus == NodeProcessStatus.INCOMPLETE) {
            System.out.println("Root relaxation is incomplete or uncertified; stopping B&P without an optimality claim.");
            return new BranchAndPriceResult(
                    Double.NaN, false, exploredNodes, bestIntegerColumns,
                    (System.currentTimeMillis() - startTime) / 1000.0);
        }

        if (rootStatus == NodeProcessStatus.INFEASIBLE) {
            System.out.println("Root node infeasible. Problem has no solution.");
            return new BranchAndPriceResult(
                    Double.NaN, false, exploredNodes, bestIntegerColumns,
                    (System.currentTimeMillis() - startTime) / 1000.0);
        }

        if (isIntegerFeasible(rootNode.getSolution())) {
            System.out.println("Root LP solution is integer feasible!");
            bestIntegerObjective = integerSolutionObjective(rootNode);
            bestIntegerColumns = extractIntegerColumns(rootNode);
            boolean rootOptimal = bestIntegerObjective
                    <= rootNode.getLpObjective() + boundTolerance();
            if (!rootOptimal) {
                System.out.printf("Root incumbent %.9f exceeds the certified lower bound %.9f; "
                                + "returning without an exact optimality claim.%n",
                        bestIntegerObjective, rootNode.getLpObjective());
            }
            return new BranchAndPriceResult(
                    bestIntegerObjective, rootOptimal, exploredNodes, bestIntegerColumns,
                    (System.currentTimeMillis() - startTime) / 1000.0);
        }

        // Branch at root
        List<BranchingRule> branches = selectBranchingCandidates(rootNode);
        createChildNodes(rootNode, branches);

        long elapsed = System.currentTimeMillis() - startTime;
        boolean incompleteRelaxation = false;

        // === Branch-and-Bound loop ===
        while (!openNodes.isEmpty() && exploredNodes < maxNodes
                && elapsed / 1000.0 < timeLimit) {

            BranchNode node = openNodes.poll();
            if (node == null) break;

            // Prune by bound
            if (node.getLpObjective() >= bestIntegerObjective - boundTolerance()) {
                node.setPrunedByBound(true);
                continue;
            }

            System.out.printf("\n--- Exploring Node %d (depth=%d, LP=%.4f, bestInt=%.4f) ---%n",
                    node.getNodeId(), node.getDepth(), node.getLpObjective(), bestIntegerObjective);

            NodeProcessStatus nodeStatus = processNode(node);

            if (nodeStatus == NodeProcessStatus.INCOMPLETE) {
                incompleteRelaxation = true;
                System.out.printf("  Node %d relaxation is incomplete; stopping B&P without pruning it.%n",
                        node.getNodeId());
                break;
            } else if (nodeStatus == NodeProcessStatus.INFEASIBLE) {
                node.setPrunedByInfeasibility(true);
            } else if (node.getLpObjective() >= bestIntegerObjective - boundTolerance()) {
                node.setPrunedByBound(true);
            } else if (isIntegerFeasible(node.getSolution())) {
                node.setExplored(true);
                double obj = integerSolutionObjective(node);
                if (obj < bestIntegerObjective - 1e-6) {
                    bestIntegerObjective = obj;
                    bestIntegerColumns = extractIntegerColumns(node);
                    System.out.printf("  *** New best integer solution: %.4f ***%n", obj);
                }
            } else {
                List<BranchingRule> candBranches = selectBranchingCandidates(node);
                createChildNodes(node, candBranches);
                node.setExplored(true);
            }

            exploredNodes++;
            elapsed = System.currentTimeMillis() - startTime;
        }

        double totalTime = (System.currentTimeMillis() - startTime) / 1000.0;

        System.out.println("\n==============================================");
        System.out.printf("Branch-and-Price finished: %d nodes explored, %.2f s%n",
                exploredNodes, totalTime);
        if (bestIntegerObjective < Double.MAX_VALUE) {
            System.out.printf("Best integer solution: %.4f%n", bestIntegerObjective);
        } else {
            System.out.println("No integer solution found.");
        }
        System.out.println("==============================================");

        boolean treeClosed = !incompleteRelaxation && openNodes.isEmpty();
        double reportedObjective = bestIntegerObjective < Double.MAX_VALUE
                ? bestIntegerObjective : Double.NaN;
        return new BranchAndPriceResult(
                reportedObjective,
                treeClosed && bestIntegerObjective < Double.MAX_VALUE,
                exploredNodes,
                bestIntegerColumns,
                totalTime);
    }

    /**
     * Process a branch node: solve its column generation LP relaxation.
     */
    private NodeProcessStatus processNode(BranchNode node) {
        // Create column generation solver that respects branching rules
        ColumnGenerationSolver cgSolver = new ColumnGenerationSolver(instance, this);
        cgSolver.setBranchingRules(node.getBranchingRules());
        cgSolver.setEnableCuts(enableCuts);
        cgSolver.setEnableRobustSeparation(enableRobustCuts);
        cgSolver.setCutManager(cutManager);
        cgSolver.setUseNGRoutes(useNGRoutes);
        cgSolver.setNgKSize(ngKSize);

        // Warm start with columns from parent
        for (Column col : node.getColumns()) {
            cgSolver.addExistingColumn(col);
        }

        ColumnGenerationSolver.CGResult result = cgSolver.solve();
        node.setColumns(new ArrayList<>(cgSolver.getColumns()));

        if (!result.hasCurrentRmpSolution()
                || Double.isNaN(result.getObjectiveValue())
                || Double.isInfinite(result.getObjectiveValue())) {
            System.out.printf("  [B&P] node %d has no current RMP solution (CG status=%s)%n",
                    node.getNodeId(), result.getStatus());
            node.setSolution(null);
            return NodeProcessStatus.INCOMPLETE;
        }

        if (!result.isLowerBoundProven()
                || result.getPositiveArtificialMass() > 1e-7
                || result.getPositiveRobustArtificialMass() > 1e-7) {
            System.out.printf("  [B&P] node %d relaxation is not certified: status=%s, "
                            + "artificialMass=%.9g, robustPhaseIMass=%.9g, reason=%s%n",
                    node.getNodeId(), result.getStatus(),
                    result.getPositiveArtificialMass(),
                    result.getPositiveRobustArtificialMass(),
                    result.getTerminationDetail());
            node.setSolution(null);
            return NodeProcessStatus.INCOMPLETE;
        }

        node.setSolution(result.getSolution());
        node.setLpObjective(result.getLowerBoundValue());
        return NodeProcessStatus.PROVEN;
    }

    /**
     * Select branching candidates based on the fractional LP solution.
     * Returns a list of branching rules to create child nodes from.
     */
    private List<BranchingRule> selectBranchingCandidates(BranchNode node) {
        List<BranchingRule> candidates = new ArrayList<>();
        double[] sol = node.getSolution();
        List<Column> cols = node.getColumns();

        if (sol == null || cols == null) return candidates;

        // === Strategy 1: Branch on vehicle count ===
        double totalVehicles = 0.0;
        for (int k = 0; k < sol.length && k < cols.size(); k++) {
            totalVehicles += cols.get(k).getFleetCoefficient() * sol[k];
        }

        double frac = totalVehicles - Math.floor(totalVehicles);
        if (frac > 1e-6 && frac < 1 - 1e-6) {
            BranchingRule parentRule = node.getBranchingRules().isEmpty() ? null :
                    node.getBranchingRules().get(node.getBranchingRules().size() - 1);
            candidates.add(BranchingRule.createVehicleCountDown(
                    nextNodeId++, totalVehicles, node.getDepth() + 1, parentRule));
            candidates.add(BranchingRule.createVehicleCountUp(
                    nextNodeId++, totalVehicles, node.getDepth() + 1, parentRule));
            return candidates; // Prioritize vehicle count branching
        }

        // === Strategy 2: Branch on a fractional vertex-subset outflow ===
        SetOutflowCandidate best = findBestSetOutflow(node);
        if (best != null) {
            BranchingRule parentRule = node.getBranchingRules().isEmpty() ? null :
                    node.getBranchingRules().get(node.getBranchingRules().size() - 1);
            candidates.add(BranchingRule.createSetOutflowDown(
                    nextNodeId++, best.vertexSet(), best.value(), node.getDepth() + 1, parentRule));
            candidates.add(BranchingRule.createSetOutflowUp(
                    nextNodeId++, best.vertexSet(), best.value(), node.getDepth() + 1, parentRule));
        }
        return candidates;
    }

    /**
     * Deterministic greedy set-outflow separation. The paper leaves the
     * single-vehicle-serviceability test as an NP-complete subproblem and uses
     * a heuristic; this implementation chooses the most fractional set found
     * by minimum-outflow growth. Singleton customer sets are allowed because
     * the paper's vertex-subset row does not require |S| >= 2.
     */
    private SetOutflowCandidate findBestSetOutflow(BranchNode node) {
        double[] sol = node.getSolution();
        List<Column> cols = node.getColumns();
        int firstCustomer = instance.getStartDepotIndex() + 1;
        int lastCustomer = instance.getEndDepotIndex();
        SetOutflowCandidate best = null;
        Set<String> seen = new HashSet<>();

        for (int seed = firstCustomer; seed < lastCustomer; seed++) {
            BitSet current = new BitSet(instance.getNumNodes());
            current.set(seed);
            for (int step = 0; step < instance.getNumNodes() - 2; step++) {
                if (current.cardinality() >= 1 && current.cardinality() < instance.getNumNodes() - 2) {
                    double value = setOutflow(current, cols, sol);
                    double distance = distanceToInteger(value);
                    String key = current.toString();
                    if (distance > 1e-6 && seen.add(key)
                            && (best == null || distance > best.distance() + 1e-9
                            || (Math.abs(distance - best.distance()) <= 1e-9
                            && key.compareTo(best.key()) < 0))) {
                        best = new SetOutflowCandidate((BitSet) current.clone(), value, distance, key);
                    }
                }

                int bestNode = -1;
                double bestFlow = Double.POSITIVE_INFINITY;
                for (int candidate = firstCustomer; candidate < lastCustomer; candidate++) {
                    if (current.get(candidate)) continue;
                    BitSet expanded = (BitSet) current.clone();
                    expanded.set(candidate);
                    double flow = setOutflow(expanded, cols, sol);
                    if (flow < bestFlow - 1e-9
                            || (Math.abs(flow - bestFlow) <= 1e-9
                            && (bestNode < 0 || candidate < bestNode))) {
                        bestFlow = flow;
                        bestNode = candidate;
                    }
                }
                if (bestNode < 0) break;
                current.set(bestNode);
            }
        }
        return best;
    }

    private double setOutflow(BitSet set, List<Column> cols, double[] sol) {
        double value = 0.0;
        for (int k = 0; k < cols.size() && k < sol.length; k++) {
            if (sol[k] <= 1e-9 || cols.get(k).isArtificial()) continue;
            int[] seq = cols.get(k).getNodeSequence();
            for (int i = 1; i < seq.length; i++) {
                if (set.get(seq[i - 1]) && !set.get(seq[i])) value += sol[k];
            }
        }
        return value;
    }

    private static double distanceToInteger(double value) {
        return Math.abs(value - Math.rint(value));
    }

    private record SetOutflowCandidate(BitSet vertexSet, double value,
                                       double distance, String key) {}

    /** True if pickup of request a appears before pickup of request b in the sequence. */
    private static boolean requestPickupBefore(int[] seq, int reqA, int reqB) {
        int pickupA = 1 + 2 * reqA;
        int pickupB = 1 + 2 * reqB;
        int posA = -1, posB = -1;
        for (int i = 0; i < seq.length; i++) {
            if (seq[i] == pickupA) posA = i;
            if (seq[i] == pickupB) posB = i;
        }
        if (posA < 0 || posB < 0) return false;
        return posA < posB;
    }

    /**
     * Create child nodes from branching rules and add them to the open set.
     */
    private void createChildNodes(BranchNode parentNode, List<BranchingRule> rules) {
        if (rules.size() < 2) return;

        // Left child
        BranchNode leftChild = new BranchNode(nextNodeId++, parentNode.getDepth() + 1, parentNode);
        leftChild.addBranchingRule(rules.get(0));
        leftChild.setColumns(new ArrayList<>(parentNode.getColumns()));
        leftChild.setLpObjective(parentNode.getLpObjective());
        parentNode.setLeftChild(leftChild);
        openNodes.add(leftChild);

        // Right child
        BranchNode rightChild = new BranchNode(nextNodeId++, parentNode.getDepth() + 1, parentNode);
        rightChild.addBranchingRule(rules.get(1));
        rightChild.setColumns(new ArrayList<>(parentNode.getColumns()));
        rightChild.setLpObjective(parentNode.getLpObjective());
        parentNode.setRightChild(rightChild);
        openNodes.add(rightChild);

        System.out.printf("  Created children: %s and %s%n",
                rules.get(0).getDescription(), rules.get(1).getDescription());
    }

    /**
     * Check if the LP solution is integer feasible (all θ_k ≈ 0 or 1).
     */
    private boolean isIntegerFeasible(double[] solution) {
        if (solution == null) return false;
        for (double v : solution) {
            if (v > 1e-6 && v < 1 - 1e-6) return false;
        }
        return true;
    }

    /**
     * Extract integer feasible columns from a branch node's solution.
     */
    private List<Column> extractIntegerColumns(BranchNode node) {
        List<Column> intCols = new ArrayList<>();
        double[] sol = node.getSolution();
        List<Column> cols = node.getColumns();
        if (sol == null || cols == null) return intCols;

        for (int k = 0; k < sol.length && k < cols.size(); k++) {
            if (sol[k] > 0.5) {
                intCols.add(cols.get(k));
            }
        }
        return intCols;
    }

    private double integerSolutionObjective(BranchNode node) {
        double[] sol = node.getSolution();
        List<Column> cols = node.getColumns();
        if (sol == null || cols == null) return Double.NaN;
        double objective = 0.0;
        for (int k = 0; k < sol.length && k < cols.size(); k++) {
            if (sol[k] > 0.5) objective += cols.get(k).getCost();
        }
        return objective;
    }

    public int getExploredNodes() { return exploredNodes; }

    private double boundTolerance() {
        return Math.max(1e-6,
                instance.getNumVehicles()
                        * pdp.labeling.BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE
                        + 1e-9);
    }

    /**
     * Result of the Branch-and-Price algorithm.
     */
    public static class BranchAndPriceResult {
        private final double objectiveValue;
        private final boolean optimal;
        private final int exploredNodes;
        private final List<Column> columns;
        private final double solveTime;

        public BranchAndPriceResult(double obj, boolean opt, int nodes,
                                    List<Column> cols, double time) {
            this.objectiveValue = obj;
            this.optimal = opt;
            this.exploredNodes = nodes;
            this.columns = cols;
            this.solveTime = time;
        }

        public double getObjectiveValue() { return objectiveValue; }
        public boolean isOptimal() { return optimal; }
        public int getExploredNodes() { return exploredNodes; }
        public List<Column> getColumns() { return columns; }
        public double getSolveTime() { return solveTime; }
    }
}
