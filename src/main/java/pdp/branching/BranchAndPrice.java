package pdp.branching;

import pdp.SolverConfig;
import pdp.colgen.*;
import pdp.cuts.*;
import pdp.data.*;
import pdp.labeling.BidirectionalLabelingSolver;
import pdp.solver.RouteChecker;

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

    private static final double INTEGER_TOLERANCE = 1e-6;

    public enum TreeStatus {
        OPTIMAL,
        INFEASIBLE,
        PRICING_LIMITED,
        TIME_LIMIT,
        NODE_LIMIT,
        INCUMBENT_HEURISTIC,
        NO_INCUMBENT
    }

    public enum NodeSelectionStrategy {
        BEST_BOUND,
        DEPTH_FIRST
    }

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
    private long nextDepthFirstPriority;
    private int exploredNodes;
    private int prunedByBound;
    private int prunedByInfeasibility;
    private int exactNodes;
    private int limitedNodes;
    private int infeasibleNodes;
    private int totalCgIterations;
    private int totalColumns;
    private double lastRmpObjective;
    private final List<BranchEvent> branchEvents;
    private final List<NodeRunStats> nodeRuns;
    private ColumnGenerationSolver.PricingAggregate treePricingAggregate;

    // Active (open) nodes in the branch-and-bound tree
    private final PriorityQueue<BranchNode> openNodes;
    private final NodeSelectionStrategy nodeSelectionStrategy;

    // Configuration flags
    private boolean enableCuts;
    private boolean enableRobustCuts;
    private boolean useNGRoutes;
    private int ngKSize;
    private SolverConfig.PaperInstanceGroup paperInstanceGroup;

    public BranchAndPrice(PDPTWInstance instance, CutManager cutManager,
                          int maxNodes, double timeLimit) {
        this.instance = instance;
        this.cutManager = cutManager;
        this.maxNodes = maxNodes;
        this.timeLimit = timeLimit;
        this.bestIntegerObjective = Double.MAX_VALUE;
        this.bestIntegerColumns = new ArrayList<>();
        this.nextNodeId = 0;
        this.nextDepthFirstPriority = 0L;
        this.exploredNodes = 0;
        this.prunedByBound = 0;
        this.prunedByInfeasibility = 0;
        this.exactNodes = 0;
        this.limitedNodes = 0;
        this.infeasibleNodes = 0;
        this.totalCgIterations = 0;
        this.totalColumns = 0;
        this.lastRmpObjective = Double.NaN;
        this.branchEvents = new ArrayList<>();
        this.nodeRuns = new ArrayList<>();
        this.treePricingAggregate = ColumnGenerationSolver.PricingAggregate.empty();
        this.nodeSelectionStrategy = configuredNodeSelectionStrategy();
        this.openNodes = new PriorityQueue<>(nodeComparator(nodeSelectionStrategy));
        this.enableCuts = true;
        this.enableRobustCuts = false;
        this.useNGRoutes = true; // NG relaxation (Section 4.1) for tractability
        this.ngKSize = 6;
        this.paperInstanceGroup = SolverConfig.currentPaperInstanceGroup();
    }

    public void setEnableCuts(boolean val) { this.enableCuts = val; }
    public void setEnableRobustCuts(boolean val) { this.enableRobustCuts = val; }
    public void setUseNGRoutes(boolean val) { this.useNGRoutes = val; }
    public void setNgKSize(int k) { this.ngKSize = k; }
    public void setPaperInstanceGroup(SolverConfig.PaperInstanceGroup group) {
        this.paperInstanceGroup = group == null
                ? SolverConfig.PaperInstanceGroup.UNSPECIFIED : group;
    }
    public SolverConfig.PaperInstanceGroup getPaperInstanceGroup() {
        return paperInstanceGroup;
    }
    public NodeSelectionStrategy getNodeSelectionStrategy() { return nodeSelectionStrategy; }

    private static NodeSelectionStrategy configuredNodeSelectionStrategy() {
        String value = System.getProperty("pdp.branching.nodeSelection", "BEST_BOUND");
        try {
            return NodeSelectionStrategy.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Unsupported pdp.branching.nodeSelection: " + value
                            + " (expected BEST_BOUND or DEPTH_FIRST)", ex);
        }
    }

    private static Comparator<BranchNode> nodeComparator(NodeSelectionStrategy strategy) {
        if (strategy == NodeSelectionStrategy.DEPTH_FIRST) {
            return (a, b) -> {
                int depthOrder = Integer.compare(b.getDepth(), a.getDepth());
                if (depthOrder != 0) return depthOrder;
                int priorityOrder = Long.compare(
                        b.getDepthFirstPriority(), a.getDepthFirstPriority());
                return priorityOrder != 0
                        ? priorityOrder : Integer.compare(a.getNodeId(), b.getNodeId());
            };
        }
        return (a, b) -> Double.compare(a.getLpObjective(), b.getLpObjective());
    }

    /**
     * Solve the PDPTW to integer optimality using branch-and-price.
     */
    public BranchAndPriceResult solve() {
        long startTime = System.currentTimeMillis();
        bestIntegerObjective = Double.MAX_VALUE;
        bestIntegerColumns = new ArrayList<>();
        nextNodeId = 0;
        nextDepthFirstPriority = 0L;
        exploredNodes = 0;
        prunedByBound = 0;
        prunedByInfeasibility = 0;
        exactNodes = 0;
        limitedNodes = 0;
        infeasibleNodes = 0;
        totalCgIterations = 0;
        totalColumns = 0;
        lastRmpObjective = Double.NaN;
        branchEvents.clear();
        nodeRuns.clear();
        treePricingAggregate = ColumnGenerationSolver.PricingAggregate.empty();
        openNodes.clear();
        System.out.println("==============================================");
        System.out.println("Branch-and-Price Solver");
        System.out.println("==============================================");

        // === Root node ===
        BranchNode rootNode = new BranchNode(nextNodeId++, 0, null);
        System.out.println("\n--- Root Node ---");
        NodeProcessStatus rootStatus = processNode(rootNode);
        // The root relaxation is a processed B&P node even when it closes the
        // tree immediately. Count it before handling every root exit path so
        // the reported node statistic has one consistent meaning.
        exploredNodes++;
        rootNode.setExplored(true);

        if (rootStatus == NodeProcessStatus.INCOMPLETE) {
            limitedNodes++;
            keepOpen(rootNode);
            System.out.println("Root relaxation is incomplete or uncertified; stopping B&P without an optimality claim.");
            System.out.println("Tree status: " + TreeStatus.PRICING_LIMITED);
            return new BranchAndPriceResult(
                    Double.NaN, false, exploredNodes, bestIntegerColumns,
                    (System.currentTimeMillis() - startTime) / 1000.0,
                    TreeStatus.PRICING_LIMITED, openNodes.size(), prunedByBound,
                    prunedByInfeasibility, exactNodes, limitedNodes, infeasibleNodes,
                    Double.NaN,
                    "root relaxation incomplete or uncertified",
                    totalCgIterations, totalColumns, lastRmpObjective,
                    branchEvents, nodeRuns, treePricingAggregate);
        }

        if (rootStatus == NodeProcessStatus.INFEASIBLE) {
            infeasibleNodes++;
            System.out.println("Root node infeasible. Problem has no solution.");
            System.out.println("Tree status: " + TreeStatus.INFEASIBLE);
            return new BranchAndPriceResult(
                    Double.NaN, false, exploredNodes, bestIntegerColumns,
                    (System.currentTimeMillis() - startTime) / 1000.0,
                    TreeStatus.INFEASIBLE, openNodes.size(), prunedByBound,
                    prunedByInfeasibility, exactNodes, limitedNodes, infeasibleNodes,
                    Double.NaN, "root node infeasible",
                    totalCgIterations, totalColumns, lastRmpObjective,
                    branchEvents, nodeRuns, treePricingAggregate);
        }

        IntegerIncumbentValidation rootValidation = validateIntegerIncumbent(rootNode);
        if (rootValidation.valid()) {
            exactNodes++;
            System.out.println("Root LP solution is integer feasible!");
            bestIntegerObjective = rootValidation.objective();
            bestIntegerColumns = rootValidation.columns();
            boolean rootOptimal = bestIntegerObjective
                    <= rootNode.getLpObjective() + boundTolerance();
            if (!rootOptimal) {
                System.out.printf("Root incumbent %.9f exceeds the certified lower bound %.9f; "
                                + "returning without an exact optimality claim.%n",
                        bestIntegerObjective, rootNode.getLpObjective());
            }
            System.out.printf("Tree status: %s, open=0, globalLB=%.9f, reason=%s%n",
                    rootOptimal ? TreeStatus.OPTIMAL : TreeStatus.INCUMBENT_HEURISTIC,
                    rootNode.getLpObjective(), rootOptimal
                            ? "root LP integer and bound-certified"
                            : "root integer incumbent without a matching certified bound");
            return new BranchAndPriceResult(
                    bestIntegerObjective, rootOptimal, exploredNodes, bestIntegerColumns,
                    (System.currentTimeMillis() - startTime) / 1000.0,
                    rootOptimal ? TreeStatus.OPTIMAL : TreeStatus.INCUMBENT_HEURISTIC,
                    openNodes.size(), prunedByBound, prunedByInfeasibility,
                    exactNodes, limitedNodes, infeasibleNodes,
                    rootOptimal ? rootNode.getLpObjective() : Double.NaN, rootOptimal
                            ? "root LP integer and bound-certified"
                            : "root LP integer but bound tolerance was insufficient",
                    totalCgIterations, totalColumns, lastRmpObjective,
                    branchEvents, nodeRuns, treePricingAggregate);
        }

        if (rootValidation.thetaIntegral()) {
            limitedNodes++;
            keepOpen(rootNode);
            System.out.printf("Root theta vector is integral but incumbent validation failed: %s%n",
                    rootValidation.reason());
            return new BranchAndPriceResult(
                    Double.NaN, false, exploredNodes, bestIntegerColumns,
                    (System.currentTimeMillis() - startTime) / 1000.0,
                    TreeStatus.PRICING_LIMITED, openNodes.size(), prunedByBound,
                    prunedByInfeasibility, exactNodes, limitedNodes, infeasibleNodes,
                    Double.NaN,
                    "integral theta vector failed incumbent validation: " + rootValidation.reason(),
                    totalCgIterations, totalColumns, lastRmpObjective,
                    branchEvents, nodeRuns, treePricingAggregate);
        }

        // Branch at root
        List<BranchingRule> branches = selectBranchingCandidates(rootNode);
        if (branches.size() < 2) {
            limitedNodes++;
            keepOpen(rootNode);
            double elapsedSeconds = (System.currentTimeMillis() - startTime) / 1000.0;
            System.out.println("No valid paper-compatible root branching candidate; "
                    + "stopping without an optimality claim.");
            System.out.printf("Tree status: %s, open=0, globalLB=%.9f%n",
                    TreeStatus.PRICING_LIMITED, rootNode.getLpObjective());
            return new BranchAndPriceResult(
                    Double.NaN, false, exploredNodes, bestIntegerColumns,
                    elapsedSeconds, TreeStatus.PRICING_LIMITED, openNodes.size(),
                    prunedByBound, prunedByInfeasibility,
                    exactNodes, limitedNodes, infeasibleNodes, Double.NaN,
                    "fractional root had no valid paper-compatible branch candidate",
                    totalCgIterations, totalColumns, lastRmpObjective,
                    branchEvents, nodeRuns, treePricingAggregate);
        }
        exactNodes++;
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
                prunedByBound++;
                continue;
            }

            System.out.printf("\n--- Exploring Node %d (depth=%d, LP=%.4f, bestInt=%.4f) ---%n",
                    node.getNodeId(), node.getDepth(), node.getLpObjective(), bestIntegerObjective);

            NodeProcessStatus nodeStatus = processNode(node);

            if (nodeStatus == NodeProcessStatus.INCOMPLETE) {
                incompleteRelaxation = true;
                limitedNodes++;
                keepOpen(node);
                System.out.printf("  Node %d relaxation is incomplete; stopping B&P without pruning it.%n",
                        node.getNodeId());
                exploredNodes++;
                break;
            } else if (nodeStatus == NodeProcessStatus.INFEASIBLE) {
                infeasibleNodes++;
                node.setPrunedByInfeasibility(true);
                prunedByInfeasibility++;
            } else if (node.getLpObjective() >= bestIntegerObjective - boundTolerance()) {
                exactNodes++;
                node.setPrunedByBound(true);
                prunedByBound++;
            } else {
                IntegerIncumbentValidation validation = validateIntegerIncumbent(node);
                if (validation.valid()) {
                    exactNodes++;
                    node.setExplored(true);
                    double obj = validation.objective();
                    if (obj < bestIntegerObjective - 1e-6) {
                        bestIntegerObjective = obj;
                        bestIntegerColumns = validation.columns();
                        System.out.printf("  *** New best integer solution: %.4f ***%n", obj);
                    }
                    exploredNodes++;
                    elapsed = System.currentTimeMillis() - startTime;
                    continue;
                }
                if (validation.thetaIntegral()) {
                    incompleteRelaxation = true;
                    limitedNodes++;
                    keepOpen(node);
                    System.out.printf("  Node %d theta vector is integral but incumbent validation failed: %s%n",
                            node.getNodeId(), validation.reason());
                    exploredNodes++;
                    break;
                }
                List<BranchingRule> candBranches = selectBranchingCandidates(node);
                if (candBranches.size() < 2) {
                    incompleteRelaxation = true;
                    limitedNodes++;
                    keepOpen(node);
                    System.out.printf("  Node %d has no valid paper-compatible branch candidate; "
                                    + "stopping without an optimality claim.%n",
                            node.getNodeId());
                    exploredNodes++;
                    break;
                }
                exactNodes++;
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

        TreeStatus treeStatus;
        String terminationReason;
        if (incompleteRelaxation) {
            treeStatus = TreeStatus.PRICING_LIMITED;
            terminationReason = "a node relaxation or branching decision was incomplete";
        } else if (openNodes.isEmpty() && bestIntegerObjective == Double.MAX_VALUE
                && prunedByInfeasibility == exploredNodes - 1
                && prunedByInfeasibility > 0) {
            treeStatus = TreeStatus.INFEASIBLE;
            terminationReason = "all branch-and-bound nodes proven infeasible; no incumbent";
        } else if (openNodes.isEmpty() && bestIntegerObjective < Double.MAX_VALUE) {
            treeStatus = TreeStatus.OPTIMAL;
            terminationReason = "all branch-and-bound nodes processed or pruned";
        } else if (elapsed / 1000.0 >= timeLimit) {
            treeStatus = TreeStatus.TIME_LIMIT;
            terminationReason = "branch-and-bound time limit reached";
        } else if (exploredNodes >= maxNodes) {
            treeStatus = TreeStatus.NODE_LIMIT;
            terminationReason = "branch-and-bound node limit reached";
        } else if (bestIntegerObjective < Double.MAX_VALUE) {
            treeStatus = TreeStatus.INCUMBENT_HEURISTIC;
            terminationReason = "tree stopped with open nodes";
        } else {
            treeStatus = TreeStatus.NO_INCUMBENT;
            terminationReason = "tree closed without an incumbent";
        }
        boolean treeClosed = treeStatus == TreeStatus.OPTIMAL;
        double reportedObjective = bestIntegerObjective < Double.MAX_VALUE
                ? bestIntegerObjective : Double.NaN;
        // A lower bound is exported only with a fully certified optimal tree.
        // Limited, time-limited, node-limited and infeasible outcomes must not
        // expose a stale or partial queue bound as a proof certificate.
        double globalLowerBound = treeStatus == TreeStatus.OPTIMAL
                ? globalLowerBound() : Double.NaN;
        System.out.printf("Tree status: %s, open=%d, prunedByBound=%d, "
                        + "prunedByInfeasibility=%d, exact=%d, limited=%d, "
                        + "infeasible=%d, globalLB=%s%n",
                treeStatus, openNodes.size(), prunedByBound,
                prunedByInfeasibility, exactNodes, limitedNodes, infeasibleNodes,
                formatBound(globalLowerBound));
        return new BranchAndPriceResult(
                reportedObjective,
                treeClosed && bestIntegerObjective < Double.MAX_VALUE,
                exploredNodes,
                bestIntegerColumns,
                totalTime, treeStatus, openNodes.size(), prunedByBound,
                prunedByInfeasibility, exactNodes, limitedNodes, infeasibleNodes,
                globalLowerBound, terminationReason,
                totalCgIterations, totalColumns, lastRmpObjective,
                branchEvents, nodeRuns, treePricingAggregate);
    }

    private void keepOpen(BranchNode node) {
        if (node != null) openNodes.add(node);
    }

    /**
     * Process a branch node: solve its column generation LP relaxation.
     */
    private NodeProcessStatus processNode(BranchNode node) {
        boolean vehicleFirst = paperInstanceGroup.usesVehicleBranchBeforeCuts()
                && enableCuts && cutManager != null;
        NodeSolveSummary summary = new NodeSolveSummary();

        ColumnGenerationSolver.CGResult first = solveNodeRelaxation(
                node, vehicleFirst ? false : enableCuts, node.getColumns());
        if (vehicleFirst) summary.addStageA(first);
        else summary.addSinglePass(first);

        NodeProcessStatus firstStatus = classifyNodeResult(first);
        ColumnGenerationSolver.CGResult result = first;
        if (vehicleFirst && firstStatus == NodeProcessStatus.PROVEN
                && isVehicleCountIntegral(first)) {
            result = solveNodeRelaxation(node, true, first.getColumns());
            summary.addStageB(result);
        }

        recordNodeRun(node, result, summary);
        return applyNodeResult(node, result, classifyNodeResult(result));
    }

    private ColumnGenerationSolver.CGResult solveNodeRelaxation(
            BranchNode node, boolean allowNewCutSeparation,
            List<Column> warmStartColumns) {
        ColumnGenerationSolver cgSolver = new ColumnGenerationSolver(instance, this);
        cgSolver.setBranchingRules(node.getBranchingRules());
        cgSolver.setAllowNewCutSeparation(allowNewCutSeparation);
        cgSolver.setEnableRobustSeparation(enableRobustCuts);
        cgSolver.setCutManager(cutManager);
        cgSolver.setUseNGRoutes(useNGRoutes);
        cgSolver.setNgKSize(ngKSize);

        for (Column col : warmStartColumns) {
            cgSolver.addExistingColumn(col);
        }
        return cgSolver.solve();
    }

    private void recordNodeRun(BranchNode node,
                               ColumnGenerationSolver.CGResult result,
                               NodeSolveSummary summary) {
        totalCgIterations += summary.iterations;
        totalColumns = Math.max(totalColumns, summary.peakColumnPool);
        lastRmpObjective = result.getObjectiveValue();
        NodeRunStats nodeRun = NodeRunStats.from(node, result, summary);
        nodeRuns.add(nodeRun);
        treePricingAggregate = treePricingAggregate.plus(summary.pricingAggregate);
        node.setColumns(result.getColumns());
    }

    private NodeProcessStatus classifyNodeResult(
            ColumnGenerationSolver.CGResult result) {
        if (result.getStatus() == ColumnGenerationSolver.CGStatus.RMP_INFEASIBLE) {
            if (result.isInfeasibilityProven()) {
                return NodeProcessStatus.INFEASIBLE;
            }
            return NodeProcessStatus.INCOMPLETE;
        }

        if (!result.hasCurrentRmpSolution()
                || Double.isNaN(result.getObjectiveValue())
                || Double.isInfinite(result.getObjectiveValue())) {
            return NodeProcessStatus.INCOMPLETE;
        }

        if (!result.isLowerBoundProven()
                || result.getPositiveArtificialMass() > 1e-7
                || result.getPositiveRobustArtificialMass() > 1e-7
                || result.getPositiveBranchArtificialMass() > 1e-7) {
            return NodeProcessStatus.INCOMPLETE;
        }
        return NodeProcessStatus.PROVEN;
    }

    private NodeProcessStatus applyNodeResult(
            BranchNode node, ColumnGenerationSolver.CGResult result,
            NodeProcessStatus status) {
        if (status == NodeProcessStatus.INFEASIBLE) {
            System.out.printf("  [B&P] node %d infeasible by %s%n",
                    node.getNodeId(), result.getInfeasibilityProof());
            node.setSolution(null);
            return status;
        }
        if (status == NodeProcessStatus.INCOMPLETE) {
            if (result.getStatus() == ColumnGenerationSolver.CGStatus.RMP_INFEASIBLE) {
                System.out.printf("  [B&P] node %d reported RMP infeasible without a proof%n",
                        node.getNodeId());
            } else if (!result.hasCurrentRmpSolution()
                    || !Double.isFinite(result.getObjectiveValue())) {
                System.out.printf("  [B&P] node %d has no current RMP solution (CG status=%s)%n",
                        node.getNodeId(), result.getStatus());
            } else {
            System.out.printf("  [B&P] node %d relaxation is not certified: status=%s, "
                            + "artificialMass=%.9g, robustPhaseIMass=%.9g, "
                            + "branchPhaseIMass=%.9g, reason=%s%n",
                    node.getNodeId(), result.getStatus(),
                    result.getPositiveArtificialMass(),
                    result.getPositiveRobustArtificialMass(),
                    result.getPositiveBranchArtificialMass(),
                    result.getTerminationDetail());
            }
            node.setSolution(null);
            return status;
        }

        node.setSolution(result.getSolution());
        node.setLpObjective(result.getLowerBoundValue());
        return status;
    }

    private static boolean isVehicleCountIntegral(
            ColumnGenerationSolver.CGResult result) {
        double activity = vehicleActivity(result.getColumns(), result.getSolution());
        return Double.isFinite(activity)
                && Math.abs(activity - Math.rint(activity)) <= INTEGER_TOLERANCE;
    }

    private static double vehicleActivity(List<Column> columns, double[] solution) {
        if (columns == null || solution == null) return Double.NaN;
        double activity = 0.0;
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            activity += columns.get(k).getFleetCoefficient() * solution[k];
        }
        return activity;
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
            branchEvents.add(BranchEvent.of(node, BranchingRule.BranchType.VEHICLE_COUNT,
                    totalVehicles, null, candidates));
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
            branchEvents.add(BranchEvent.of(node, BranchingRule.BranchType.SET_OUTFLOW,
                    best.value(), best.vertexSet(), candidates));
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
        leftChild.setDepthFirstPriority(nextDepthFirstPriority++);
        leftChild.addBranchingRule(rules.get(0));
        leftChild.setColumns(new ArrayList<>(parentNode.getColumns()));
        leftChild.setLpObjective(parentNode.getLpObjective());
        parentNode.setLeftChild(leftChild);
        openNodes.add(leftChild);

        // Right child
        BranchNode rightChild = new BranchNode(nextNodeId++, parentNode.getDepth() + 1, parentNode);
        rightChild.setDepthFirstPriority(nextDepthFirstPriority++);
        rightChild.addBranchingRule(rules.get(1));
        rightChild.setColumns(new ArrayList<>(parentNode.getColumns()));
        rightChild.setLpObjective(parentNode.getLpObjective());
        parentNode.setRightChild(rightChild);
        openNodes.add(rightChild);

        System.out.printf("  Created children: %s and %s%n",
                rules.get(0).getDescription(), rules.get(1).getDescription());
    }

    /**
     * Validate a candidate integer master solution before it can become an incumbent.
     * This audit deliberately mirrors the master row semantics instead of trusting
     * the LP vector alone.
     */
    public IntegerIncumbentValidation validateIntegerIncumbent(BranchNode node) {
        double[] solution = node == null ? null : node.getSolution();
        List<Column> columns = node == null ? null : node.getColumns();
        if (solution == null || columns == null) {
            return IntegerIncumbentValidation.invalid(false, "missing solution or columns");
        }
        if (solution.length != columns.size()) {
            return IntegerIncumbentValidation.invalid(false,
                    "solution/column length mismatch: " + solution.length + " vs " + columns.size());
        }

        boolean thetaIntegral = true;
        List<Column> selected = new ArrayList<>();
        Set<Integer> covered = new HashSet<>();
        double objective = 0.0;
        double fleetUsage = 0.0;

        for (int k = 0; k < solution.length; k++) {
            double theta = solution[k];
            if (!Double.isFinite(theta)) {
                return IntegerIncumbentValidation.invalid(false, "theta[" + k + "] is not finite");
            }
            if (Math.abs(theta - Math.rint(theta)) > INTEGER_TOLERANCE) {
                thetaIntegral = false;
            }
            if (theta < -INTEGER_TOLERANCE || theta > 1.0 + INTEGER_TOLERANCE
                    || (theta > INTEGER_TOLERANCE && theta < 1.0 - INTEGER_TOLERANCE)) {
                return IntegerIncumbentValidation.invalid(thetaIntegral,
                        "theta[" + k + "] is not binary: " + theta);
            }
            if (theta <= 0.5) continue;

            Column column = columns.get(k);
            if (column.isArtificial()) {
                return IntegerIncumbentValidation.invalid(thetaIntegral,
                        "selected artificial column " + column.getId());
            }
            if (!Double.isFinite(column.getCost())) {
                return IntegerIncumbentValidation.invalid(thetaIntegral,
                        "selected column " + column.getId() + " has non-finite cost");
            }
            RouteValidation routeValidation = validateSelectedRoute(column, covered);
            if (!routeValidation.valid()) {
                return IntegerIncumbentValidation.invalid(thetaIntegral, routeValidation.reason());
            }
            if (!Double.isFinite(column.getFleetCoefficient())
                    || column.getFleetCoefficient() < -INTEGER_TOLERANCE) {
                return IntegerIncumbentValidation.invalid(thetaIntegral,
                        "selected column " + column.getId() + " has invalid fleet coefficient");
            }
            selected.add(column);
            objective += routeValidation.cost();
            fleetUsage += column.getFleetCoefficient();
        }

        if (selected.size() > instance.getNumVehicles()
                || fleetUsage > instance.getNumVehicles() + INTEGER_TOLERANCE) {
            return IntegerIncumbentValidation.invalid(thetaIntegral,
                    String.format(Locale.ROOT,
                            "selected routes exceed fleet: count=%d usage=%.6f limit=%d",
                            selected.size(), fleetUsage, instance.getNumVehicles()));
        }
        if (covered.size() != instance.getNumRequests()) {
            return IntegerIncumbentValidation.invalid(thetaIntegral,
                    "request coverage is incomplete: " + covered.size()
                            + " / " + instance.getNumRequests());
        }
        for (int requestId = 0; requestId < instance.getNumRequests(); requestId++) {
            if (!covered.contains(requestId)) {
                return IntegerIncumbentValidation.invalid(thetaIntegral,
                        "request " + requestId + " is not covered exactly once");
            }
        }

        for (BranchingRule rule : node.getBranchingRules()) {
            double lhs = 0.0;
            for (Column column : selected) {
                lhs += branchCoefficient(rule, column);
            }
            if (!satisfiesBranchingRule(rule, lhs)) {
                return IntegerIncumbentValidation.invalid(thetaIntegral,
                        "branch row violated: " + rule.getDescription() + " lhs=" + lhs);
            }
        }

        if (!Double.isFinite(node.getLpObjective())
                || Math.abs(objective - node.getLpObjective()) > objectiveTolerance()) {
            return IntegerIncumbentValidation.invalid(thetaIntegral,
                    String.format(Locale.ROOT,
                            "objective mismatch: routes=%.9f node=%.9f",
                            objective, node.getLpObjective()));
        }
        return IntegerIncumbentValidation.accepted(selected, objective);
    }

    private RouteValidation validateSelectedRoute(Column column, Set<Integer> covered) {
        int[] sequence = column.getNodeSequence();
        if (sequence == null || sequence.length < 2) {
            return RouteValidation.invalid(
                    "selected column " + column.getId() + " has an invalid sequence");
        }
        List<Integer> path = new ArrayList<>(sequence.length);
        Map<Integer, int[]> requestCounts = new HashMap<>();
        double routeCost = sequence.length > 2 ? instance.getVehicleFixedCost() : 0.0;
        for (int position = 0; position < sequence.length; position++) {
            int nodeIndex = sequence[position];
            if (nodeIndex < 0 || nodeIndex >= instance.getNumNodes()) {
                return RouteValidation.invalid(
                        "selected column " + column.getId() + " references node " + nodeIndex);
            }
            path.add(nodeIndex);
            if (position > 0) {
                routeCost += instance.getTravelTime(sequence[position - 1], nodeIndex);
            }
            if (position > 0 && position < sequence.length - 1) {
                Node node = instance.getNode(nodeIndex);
                if (node.isDepot()) {
                    return RouteValidation.invalid(
                            "selected column " + column.getId() + " has an internal depot");
                }
                int requestId = node.getRequestId();
                if (requestId < 0 || requestId >= instance.getNumRequests()) {
                    return RouteValidation.invalid(
                            "selected column " + column.getId() + " has invalid request " + requestId);
                }
                int[] counts = requestCounts.computeIfAbsent(requestId, ignored -> new int[2]);
                if (node.isPickup()) counts[0]++;
                if (node.isDelivery()) counts[1]++;
            }
        }
        if (!RouteChecker.isRouteFeasible(instance, path)) {
            return RouteValidation.invalid(
                    "selected column " + column.getId() + " fails RouteChecker");
        }
        if (Math.abs(routeCost - column.getCost()) > routeCostTolerance(column.getCost())) {
            return RouteValidation.invalid(String.format(Locale.ROOT,
                    "selected column %d cost mismatch: route=%.9f column=%.9f",
                    column.getId(), routeCost, column.getCost()));
        }

        Set<Integer> routeRequests = new HashSet<>();
        for (Map.Entry<Integer, int[]> entry : requestCounts.entrySet()) {
            int[] counts = entry.getValue();
            if (counts[0] != 1 || counts[1] != 1) {
                return RouteValidation.invalid(
                        "selected column " + column.getId()
                                + " does not contain exactly one pickup/delivery for request "
                                + entry.getKey());
            }
            routeRequests.add(entry.getKey());
        }
        if (!routeRequests.equals(column.getServedRequests())) {
            return RouteValidation.invalid(
                    "selected column " + column.getId()
                            + " served-request metadata disagrees with route");
        }
        for (int requestId : routeRequests) {
            if (!covered.add(requestId)) {
                return RouteValidation.invalid(
                        "request " + requestId + " is covered by multiple selected routes");
            }
        }
        return RouteValidation.valid(routeCost);
    }

    private double branchCoefficient(BranchingRule rule, Column column) {
        if (column.isArtificial()) return 0.0;
        if (rule.getType() == BranchingRule.BranchType.PRECEDENCE) {
            return rule.isSatisfiedBy(column.getNodeSequence()) ? 1.0 : 0.0;
        }
        if (rule.getType() == BranchingRule.BranchType.VEHICLE_COUNT) {
            return column.getFleetCoefficient();
        }
        if (rule.getType() == BranchingRule.BranchType.ARC_FORBID
                || rule.getType() == BranchingRule.BranchType.ARC_FORCE) {
            int[] sequence = column.getNodeSequence();
            for (int i = 1; i < sequence.length; i++) {
                if (sequence[i - 1] == rule.getNodeA() && sequence[i] == rule.getNodeB()) {
                    return 1.0;
                }
            }
            return 0.0;
        }
        return rule.getRouteCoefficient(column.getNodeSequence(), instance);
    }

    private boolean satisfiesBranchingRule(BranchingRule rule, double lhs) {
        double rhs = rule.getRowRhs();
        switch (rule.getType()) {
            case VEHICLE_COUNT:
            case SET_OUTFLOW:
                return rule.isLeftBranch()
                        ? lhs <= rhs + INTEGER_TOLERANCE
                        : lhs >= rhs - INTEGER_TOLERANCE;
            case ARC_FORBID:
                return Math.abs(lhs) <= INTEGER_TOLERANCE;
            case ARC_FORCE:
            case PRECEDENCE:
                return lhs >= 1.0 - INTEGER_TOLERANCE;
            default:
                return false;
        }
    }

    private double objectiveTolerance() {
        return boundTolerance();
    }

    private static double routeCostTolerance(double cost) {
        return Math.max(1e-6, Math.abs(cost) * 1e-9);
    }

    public int getExploredNodes() { return exploredNodes; }

    private double globalLowerBound() {
        if (openNodes.isEmpty()) {
            return bestIntegerObjective < Double.MAX_VALUE ? bestIntegerObjective : Double.NaN;
        }
        double bound = Double.POSITIVE_INFINITY;
        for (BranchNode node : openNodes) {
            bound = Math.min(bound, node.getLpObjective());
        }
        return Double.isFinite(bound) ? bound : Double.NaN;
    }

    private String formatBound(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.9f", value) : "NaN";
    }

    private double boundTolerance() {
        return Math.max(1e-6,
                instance.getNumVehicles()
                        * pdp.labeling.BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE
                        + 1e-9);
    }

    private record RouteValidation(boolean valid, double cost, String reason) {
        private static RouteValidation valid(double cost) {
            return new RouteValidation(true, cost, "ok");
        }

        private static RouteValidation invalid(String reason) {
            return new RouteValidation(false, Double.NaN, reason);
        }
    }

    public record IntegerIncumbentValidation(boolean valid, boolean thetaIntegral,
                                             double objective, List<Column> columns,
                                             String reason) {
        public IntegerIncumbentValidation {
            columns = List.copyOf(columns);
        }

        private static IntegerIncumbentValidation accepted(List<Column> columns,
                                                            double objective) {
            return new IntegerIncumbentValidation(true, true, objective, columns, "ok");
        }

        private static IntegerIncumbentValidation invalid(boolean thetaIntegral,
                                                           String reason) {
            return new IntegerIncumbentValidation(
                    false, thetaIntegral, Double.NaN, Collections.emptyList(), reason);
        }
    }

    /** Immutable snapshot of a paper-compatible branching decision. */
    public record BranchEvent(int nodeId, int depth, BranchingRule.BranchType type,
                              double activity, BitSet vertexSet,
                              double downRhs, double upRhs) {
        public BranchEvent {
            vertexSet = vertexSet == null ? null : (BitSet) vertexSet.clone();
        }

        @Override
        public BitSet vertexSet() {
            return vertexSet == null ? null : (BitSet) vertexSet.clone();
        }

        private static BranchEvent of(BranchNode node, BranchingRule.BranchType type,
                                      double activity, BitSet vertexSet,
                                      List<BranchingRule> children) {
            return new BranchEvent(node.getNodeId(), node.getDepth(), type, activity,
                    vertexSet, children.get(0).getRowRhs(), children.get(1).getRowRhs());
        }
    }

    private static final class NodeSolveSummary {
        int stageACalls;
        int stageBCalls;
        int cgPasses;
        int iterations;
        int peakColumnPool;
        double solveTime;
        double stageAVehicleActivity = Double.NaN;
        ColumnGenerationSolver.PricingAggregate pricingAggregate =
                ColumnGenerationSolver.PricingAggregate.empty();

        void addStageA(ColumnGenerationSolver.CGResult result) {
            stageACalls++;
            stageAVehicleActivity = vehicleActivity(
                    result.getColumns(), result.getSolution());
            add(result);
        }

        void addStageB(ColumnGenerationSolver.CGResult result) {
            stageBCalls++;
            add(result);
        }

        void addSinglePass(ColumnGenerationSolver.CGResult result) {
            add(result);
        }

        private void add(ColumnGenerationSolver.CGResult result) {
            cgPasses++;
            iterations += result.getIterations();
            solveTime += result.getSolveTime();
            peakColumnPool = Math.max(peakColumnPool, result.getColumns().size());
            pricingAggregate = pricingAggregate.plus(result.getPricingAggregate());
        }
    }

    /** Immutable snapshot of one B&P node that actually ran column generation. */
    public record NodeRunStats(
            int nodeId,
            int parentNodeId,
            int depth,
            int branchingRuleCount,
            Boolean upBranch,
            long depthFirstPriority,
            int stageACalls,
            int stageBCalls,
            int cgPasses,
            double stageAVehicleActivity,
            String nodeStatus,
            ColumnGenerationSolver.CGStatus cgStatus,
            String terminationDetail,
            int iterations,
            double solveTime,
            int columnPoolSize,
            int numConstraints,
            long modelVersion,
            long solvedVersion,
            boolean currentRmpSolution,
            double objectiveValue,
            boolean lowerBoundProven,
            double lowerBoundValue,
            ColumnGenerationSolver.InfeasibilityProof infeasibilityProof,
            int positiveArtificialColumns,
            double positiveArtificialMass,
            int positiveRobustArtificialRows,
            double positiveRobustArtificialMass,
            int positiveBranchArtificialRows,
            double positiveBranchArtificialMass,
            int activeSrRows,
            int activeRobustRows,
            int activeRciRows,
            int activeTwoPathRows,
            int activeOtherRobustRows,
            int activeBranchRows,
            String finalPricingTermination,
            Boolean finalPricingExhaustive,
            ColumnGenerationSolver.PricingAggregate pricingAggregate) {

        private static NodeRunStats from(
                BranchNode node, ColumnGenerationSolver.CGResult result,
                NodeSolveSummary summary) {
            int rciRows = 0;
            int twoPathRows = 0;
            for (CutManager.RobustRow row : result.getActiveRobustRows()) {
                String family = row.getFamily() == null
                        ? "" : row.getFamily().toUpperCase(Locale.ROOT);
                if (family.startsWith("RCI")) rciRows++;
                else if (family.startsWith("2PATH")) twoPathRows++;
            }
            int robustRows = result.getActiveRobustRows().size();
            BidirectionalLabelingSolver.PricingResult last =
                    result.hasCurrentRmpSolution()
                            ? result.getLastPricingResult() : null;
            List<BranchingRule> rules = node.getBranchingRules();
            Boolean upBranch = rules.isEmpty()
                    ? null : !rules.get(rules.size() - 1).isLeftBranch();
            return new NodeRunStats(
                    node.getNodeId(),
                    node.getParent() == null ? -1 : node.getParent().getNodeId(),
                    node.getDepth(),
                    node.getBranchingRules().size(),
                    upBranch,
                    node.getDepthFirstPriority(),
                    summary.stageACalls,
                    summary.stageBCalls,
                    summary.cgPasses,
                    summary.stageAVehicleActivity,
                    classify(result),
                    result.getStatus(),
                    result.getTerminationDetail(),
                    summary.iterations,
                    summary.solveTime,
                    summary.peakColumnPool,
                    result.getNumConstraints(),
                    result.getModelVersion(),
                    result.getSolvedVersion(),
                    result.hasCurrentRmpSolution(),
                    result.getObjectiveValue(),
                    result.isLowerBoundProven(),
                    result.getLowerBoundValue(),
                    result.getInfeasibilityProof(),
                    result.getPositiveArtificialColumns(),
                    result.getPositiveArtificialMass(),
                    result.getPositiveRobustArtificialRows(),
                    result.getPositiveRobustArtificialMass(),
                    result.getPositiveBranchArtificialRows(),
                    result.getPositiveBranchArtificialMass(),
                    result.getActiveCuts().size(),
                    robustRows,
                    rciRows,
                    twoPathRows,
                    robustRows - rciRows - twoPathRows,
                    result.getActiveBranchingRules().size(),
                    last == null ? null : last.getTermination().name(),
                    last == null ? null : last.isExhaustive(),
                    summary.pricingAggregate);
        }

        private static String classify(ColumnGenerationSolver.CGResult result) {
            if (result.getStatus() == ColumnGenerationSolver.CGStatus.RMP_INFEASIBLE) {
                return result.isInfeasibilityProven() ? "INFEASIBLE" : "INCOMPLETE";
            }
            if (!result.hasCurrentRmpSolution()
                    || !Double.isFinite(result.getObjectiveValue())
                    || !result.isLowerBoundProven()
                    || result.getPositiveArtificialMass() > 1e-7
                    || result.getPositiveRobustArtificialMass() > 1e-7
                    || result.getPositiveBranchArtificialMass() > 1e-7) {
                return "INCOMPLETE";
            }
            return "PROVEN";
        }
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
        private final TreeStatus treeStatus;
        private final int openNodes;
        private final int prunedByBound;
        private final int prunedByInfeasibility;
        private final int exactNodes;
        private final int limitedNodes;
        private final int infeasibleNodes;
        private final double globalLowerBound;
        private final String terminationReason;
        private final int cgIterations;
        private final int totalColumns;
        private final double currentRmpObjective;
        private final List<BranchEvent> branchEvents;
        private final List<NodeRunStats> nodeRuns;
        private final ColumnGenerationSolver.PricingAggregate pricingAggregate;

        public BranchAndPriceResult(double obj, boolean opt, int nodes,
                                    List<Column> cols, double time) {
            this(obj, opt, nodes, cols, time,
                    opt ? TreeStatus.OPTIMAL : TreeStatus.NO_INCUMBENT,
                    0, 0, 0, 0, 0, 0,
                    Double.NaN, "legacy result constructor",
                    0, 0, Double.NaN, Collections.emptyList(),
                    Collections.emptyList(),
                    ColumnGenerationSolver.PricingAggregate.empty());
        }

        public BranchAndPriceResult(double obj, boolean opt, int nodes,
                                    List<Column> cols, double time, TreeStatus treeStatus,
                                    int openNodes, int prunedByBound,
                                    int prunedByInfeasibility, int exactNodes,
                                    int limitedNodes, int infeasibleNodes,
                                    double globalLowerBound,
                                    String terminationReason, int cgIterations,
                                    int totalColumns, double currentRmpObjective,
                                    List<BranchEvent> branchEvents) {
            this(obj, opt, nodes, cols, time, treeStatus, openNodes,
                    prunedByBound, prunedByInfeasibility, exactNodes,
                    limitedNodes, infeasibleNodes, globalLowerBound,
                    terminationReason, cgIterations, totalColumns,
                    currentRmpObjective, branchEvents, Collections.emptyList(),
                    ColumnGenerationSolver.PricingAggregate.empty());
        }

        public BranchAndPriceResult(double obj, boolean opt, int nodes,
                                    List<Column> cols, double time, TreeStatus treeStatus,
                                    int openNodes, int prunedByBound,
                                    int prunedByInfeasibility, int exactNodes,
                                    int limitedNodes, int infeasibleNodes,
                                    double globalLowerBound,
                                    String terminationReason, int cgIterations,
                                    int totalColumns, double currentRmpObjective,
                                    List<BranchEvent> branchEvents,
                                    List<NodeRunStats> nodeRuns,
                                    ColumnGenerationSolver.PricingAggregate pricingAggregate) {
            this.objectiveValue = obj;
            this.optimal = opt;
            this.exploredNodes = nodes;
            this.columns = cols;
            this.solveTime = time;
            this.treeStatus = treeStatus;
            this.openNodes = openNodes;
            this.prunedByBound = prunedByBound;
            this.prunedByInfeasibility = prunedByInfeasibility;
            this.exactNodes = exactNodes;
            this.limitedNodes = limitedNodes;
            this.infeasibleNodes = infeasibleNodes;
            this.globalLowerBound = globalLowerBound;
            this.terminationReason = terminationReason;
            this.cgIterations = cgIterations;
            this.totalColumns = totalColumns;
            this.currentRmpObjective = currentRmpObjective;
            this.branchEvents = List.copyOf(branchEvents);
            this.nodeRuns = List.copyOf(nodeRuns);
            this.pricingAggregate = pricingAggregate == null
                    ? ColumnGenerationSolver.PricingAggregate.empty()
                    : pricingAggregate;
        }

        public double getObjectiveValue() { return objectiveValue; }
        public boolean isOptimal() { return optimal; }
        public int getExploredNodes() { return exploredNodes; }
        public List<Column> getColumns() { return columns; }
        public double getSolveTime() { return solveTime; }
        public TreeStatus getTreeStatus() { return treeStatus; }
        public int getOpenNodes() { return openNodes; }
        public int getPrunedByBound() { return prunedByBound; }
        public int getPrunedByInfeasibility() { return prunedByInfeasibility; }
        public int getExactNodes() { return exactNodes; }
        public int getLimitedNodes() { return limitedNodes; }
        public int getInfeasibleNodes() { return infeasibleNodes; }
        public double getGlobalLowerBound() { return globalLowerBound; }
        public String getTerminationReason() { return terminationReason; }
        public int getCgIterations() { return cgIterations; }
        /** Compatibility alias; this is the peak node column-pool size. */
        public int getTotalColumns() { return totalColumns; }
        public int getPeakColumnPool() { return totalColumns; }
        public long getCumulativeInsertedColumns() {
            return pricingAggregate.getTotalGeneratedColumns();
        }
        public long getDuplicateColumns() {
            return pricingAggregate.getTotalDuplicateColumns();
        }
        public double getCurrentRmpObjective() { return currentRmpObjective; }
        public List<BranchEvent> getBranchEvents() { return branchEvents; }
        public List<NodeRunStats> getNodeRuns() { return nodeRuns; }
        public ColumnGenerationSolver.PricingAggregate getPricingAggregate() {
            return pricingAggregate;
        }
        public int getPeakActiveRciRows() {
            return nodeRuns.stream().mapToInt(NodeRunStats::activeRciRows).max().orElse(0);
        }
        public int getPeakActiveTwoPathRows() {
            return nodeRuns.stream().mapToInt(NodeRunStats::activeTwoPathRows).max().orElse(0);
        }
        public int getPeakActiveOtherRobustRows() {
            return nodeRuns.stream().mapToInt(NodeRunStats::activeOtherRobustRows)
                    .max().orElse(0);
        }
        public int getPeakActiveBranchRows() {
            return nodeRuns.stream().mapToInt(NodeRunStats::activeBranchRows).max().orElse(0);
        }
    }
}
