package pdp.solver;

import pdp.SolverConfig;
import pdp.data.*;
import pdp.colgen.*;
import pdp.cuts.*;
import pdp.branching.*;

import java.util.*;

/**
 * Main PDPTW solver using column generation with bidirectional labeling.
 *
 * Integrates all algorithm components from Gschwind et al. (2018):
 * - Section 3: Bidirectional labeling (pricing subproblem)
 * - Section 4.1: NG-route relaxation for pricing
 * - Section 4.2: Subset-Row cuts for strengthening LP relaxation
 * - Section 5: Branch-and-Price for integer solutions
 */
public class PDPTWSolver {

    private final PDPTWInstance instance;

    // Configuration
    private boolean enableBranchAndPrice;
    private boolean enableCuts;
    private boolean enableRobustCuts;
    private boolean enableNGRoutes;
    private int ngKSize;
    private int maxBranchNodes;
    private double timeLimit;
    private SolverConfig.PaperInstanceGroup paperInstanceGroup;

    // Results
    private Solution solution;
    private double bestObjective;
    private int exploredNodes;
    private CutManager cutManager;
    private ColumnGenerationSolver.CGResult lastCGResult;

    public PDPTWSolver(PDPTWInstance instance) {
        this.instance = instance;
        this.bestObjective = Double.MAX_VALUE;
        boolean paperExact = SolverConfig.isPaperExactProfile();
        this.enableBranchAndPrice = paperExact;
        this.enableCuts = true;
        this.enableRobustCuts = paperExact;
        this.enableNGRoutes = !paperExact;
        this.ngKSize = 6;
        this.maxBranchNodes = paperExact
                ? SolverConfig.PAPER_EXACT_MAX_BRANCH_NODES : 100;
        this.timeLimit = paperExact
                ? SolverConfig.PAPER_EXACT_TIME_LIMIT_SECONDS : 300.0;
        this.paperInstanceGroup = SolverConfig.currentPaperInstanceGroup();
    }

    // === Configuration ===

    public void setEnableBranchAndPrice(boolean val) { this.enableBranchAndPrice = val; }
    public void setEnableCuts(boolean val) { this.enableCuts = val; }
    public void setEnableRobustCuts(boolean val) { this.enableRobustCuts = val; }
    public void setEnableNGRoutes(boolean val) { this.enableNGRoutes = val; }
    public void setNgKSize(int k) { this.ngKSize = k; }
    public void setMaxBranchNodes(int n) { this.maxBranchNodes = n; }
    public void setTimeLimit(double sec) { this.timeLimit = sec; }
    public void setPaperInstanceGroup(SolverConfig.PaperInstanceGroup group) {
        this.paperInstanceGroup = group == null
                ? SolverConfig.PaperInstanceGroup.UNSPECIFIED : group;
    }
    public boolean isBranchAndPriceEnabled() { return enableBranchAndPrice; }
    public boolean areCutsEnabled() { return enableCuts; }
    public boolean areRobustCutsEnabled() { return enableRobustCuts; }
    public boolean areNGRoutesEnabled() { return enableNGRoutes; }
    public int getMaxBranchNodes() { return maxBranchNodes; }
    public double getTimeLimit() { return timeLimit; }
    public SolverConfig.PaperInstanceGroup getPaperInstanceGroup() {
        return paperInstanceGroup;
    }

    // === Main solve method ===

    /**
     * Solve the PDPTW with full algorithm support.
     */
    public Solution solve() {
        long totalStart = System.currentTimeMillis();

        System.out.println("==============================================");
        System.out.println("PDPTW Solver - Gschwind, Irnich, Rothenbächer, Tilk (2018)");
        System.out.println("\"Bidirectional labeling in column-generation\"");
    System.out.println("\"algorithms for pickup-and-delivery problems\"");
        System.out.println("==============================================");
        System.out.println("Instance: " + instance);
        System.out.println();
        System.out.println("Algorithm Configuration:");
        System.out.println("  - Solver profile: " + SolverConfig.currentProfile());
        System.out.println("  - Bidirectional labeling: YES");
        System.out.println("  - NG-route relaxation: " + (enableNGRoutes ? "YES (K=" + ngKSize + ")" : "NO"));
        System.out.println("  - Subset-Row cuts: " + (enableCuts ? "YES" : "NO"));
        System.out.println("  - Rounded-capacity robust cuts: "
                + (enableCuts && enableRobustCuts ? "YES" : "NO"));
        System.out.println("  - Branch-and-Price: " + (enableBranchAndPrice ? "YES" : "NO (LP only)"));
        boolean heuristicPricing = Boolean.parseBoolean(
                System.getProperty("pdp.pricing.heuristic.enabled", "false"));
        System.out.println("  - Arc-reduced heuristic pricing: "
                + (heuristicPricing
                    ? "YES (K=" + System.getProperty(
                            "pdp.pricing.heuristic.maxArcsPerNode", "8")
                        + "; ignore-open=" + System.getProperty(
                            "pdp.pricing.heuristic.ignoreOpen", "false")
                        + "; unrestricted exact fallback)"
                    : "NO"));
        System.out.println("  - Tree node selection: "
                + System.getProperty("pdp.branching.nodeSelection", "BEST_BOUND"));
        System.out.println("  - Paper instance group: " + paperInstanceGroup);
        System.out.println("  - Vehicle fixed cost: " + instance.getVehicleFixedCost());
        System.out.println(SolverConfig.configurationLine(
                enableBranchAndPrice, enableCuts, enableRobustCuts, enableNGRoutes,
                ngKSize, maxBranchNodes, timeLimit, paperInstanceGroup,
                instance.getVehicleFixedCost(), instance.isRcPlusDerived()));
        System.out.println();

        // Initialize cut manager
        this.cutManager = enableCuts ? new CutManager(instance) : null;

        if (enableBranchAndPrice) {
            // === Full Branch-and-Price ===
            System.out.println("--- Phase 1: Branch-and-Price ---");
            BranchAndPrice bap = new BranchAndPrice(instance, cutManager, maxBranchNodes, timeLimit);
            bap.setPaperInstanceGroup(paperInstanceGroup);
            bap.setEnableCuts(enableCuts);
            bap.setEnableRobustCuts(enableRobustCuts);
            bap.setUseNGRoutes(enableNGRoutes);
            bap.setNgKSize(ngKSize);

            BranchAndPrice.BranchAndPriceResult result = bap.solve();

            this.exploredNodes = result.getExploredNodes();
            this.bestObjective = result.getObjectiveValue();

            // Build solution from result
            solution = buildSolutionFromColumns(result);
        } else {
            // === LP Relaxation only ===
            System.out.println("--- Phase 1: Column Generation (LP Relaxation) ---");

            ColumnGenerationSolver cgSolver = new ColumnGenerationSolver(instance);
            cgSolver.setCutManager(cutManager);
            cgSolver.setEnableCuts(enableCuts);
            cgSolver.setEnableRobustSeparation(enableRobustCuts);
            cgSolver.setUseNGRoutes(enableNGRoutes);
            cgSolver.setNgKSize(ngKSize);

            // Apply branching rules if any (empty by default)
            cgSolver.setBranchingRules(new ArrayList<>());

            ColumnGenerationSolver.CGResult cgResult = cgSolver.solve();
            this.lastCGResult = cgResult;

            System.out.printf("\nColumn Generation Results:%n");
            System.out.printf("  CG Status: %s%n", cgResult.getStatus());
            System.out.printf("  Termination: %s%n", cgResult.getTerminationDetail());
            System.out.printf("  Current RMP Objective: %.4f%n", cgResult.getObjectiveValue());
            System.out.printf("  Proven LP Lower Bound: %s%n",
                    cgResult.isLowerBoundProven()
                            ? String.format("%.4f", cgResult.getLowerBoundValue())
                            : "unavailable");
            System.out.printf("  RMP Model Version: %d / solved %d%n",
                    cgResult.getModelVersion(), cgResult.getSolvedVersion());
            System.out.printf("  Positive Artificial Variables: %d (mass=%.9g)%n",
                    cgResult.getPositiveArtificialColumns(),
                    cgResult.getPositiveArtificialMass());
            System.out.printf("  Positive Robust Phase-I Variables: %d (mass=%.9g)%n",
                    cgResult.getPositiveRobustArtificialRows(),
                    cgResult.getPositiveRobustArtificialMass());
            System.out.printf("  Positive Branch Phase-I Variables: %d (mass=%.9g)%n",
                    cgResult.getPositiveBranchArtificialRows(),
                    cgResult.getPositiveBranchArtificialMass());
            System.out.printf("  Iterations: %d%n", cgResult.getIterations());
            System.out.printf("  Exact Pricing Calls: %d%n", cgResult.getPricingCalls());
            System.out.printf("  Heuristic Pricing Calls: %d%n",
                    cgResult.getHeuristicPricingCalls());
            System.out.printf("  Total Columns: %d%n", cgResult.getColumns().size());
            System.out.printf("  SR Cuts Generated: %d%n",
                    cutManager != null ? cutManager.getNumCuts() : 0);
            System.out.printf("  Time: %.2f s%n", cgResult.getSolveTime());

            // Extract heuristic integer solution
            System.out.println("\n--- Phase 2: Integer Solution (Heuristic) ---");
            List<Solution.PdpTour> tours = extractIntegerSolution(cgResult);
            bestObjective = 0.0;
            for (Solution.PdpTour tour : tours) {
                bestObjective += tour.getCost();
            }

            long totalTime = System.currentTimeMillis() - totalStart;
            boolean completeIncumbent = isCompleteFeasibleTours(tours);
            List<Solution.ExperimentStatsRow> experimentStats = List.of(
                    Solution.ExperimentStatsRow.fromCgNode(
                            instance.getName(), cgResult),
                    Solution.ExperimentStatsRow.fromCgTree(
                            instance.getName(), cgResult,
                            completeIncumbent ? bestObjective : Double.NaN,
                            totalTime / 1000.0));

            solution = new Solution(
                    instance, tours, bestObjective, tours.size(),
                    cgResult.getIterations(), cgResult.getColumns().size(),
                    totalTime / 1000.0,
                    cutManager != null ? cutManager.getNumCuts() : 0,
                    0, // no B&B nodes
                    cgResult.isLowerBoundProven()
                            ? Solution.SolveStatus.LP_OPTIMAL_HEURISTIC
                            : Solution.SolveStatus.INCOMPLETE_CG_HEURISTIC,
                    cgResult.getObjectiveValue(),
                    cgResult.getLowerBoundValue(),
                    experimentStats
            );
        }

        System.out.println("\n--- Final Solution ---");
        System.out.println(solution);

        return solution;
    }

    /**
     * Build a Solution from Branch-and-Price result columns.
     */
    private Solution buildSolutionFromColumns(
            BranchAndPrice.BranchAndPriceResult result) {
        List<Column> columns = result.getColumns();
        double objective = result.getObjectiveValue();
        boolean optimal = result.isOptimal()
                && result.getTreeStatus() == BranchAndPrice.TreeStatus.OPTIMAL;
        double lowerBound = optimal && Double.isFinite(result.getGlobalLowerBound())
                ? result.getGlobalLowerBound() : Double.NaN;
        List<Solution.PdpTour> tours = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            Column col = columns.get(i);
            if (col.getNodeSequence().length <= 2) continue;
            List<Integer> path = new ArrayList<>();
            for (int n : col.getNodeSequence()) path.add(n);
            double load = computeRouteLoad(path);
            tours.add(new Solution.PdpTour(i, path, col.getCost(), load));
        }

        double totalTime = result.getSolveTime();
        List<Solution.ExperimentStatsRow> experimentStats = new ArrayList<>();
        for (BranchAndPrice.NodeRunStats node : result.getNodeRuns()) {
            experimentStats.add(Solution.ExperimentStatsRow.fromBranchNode(
                    instance.getName(), result.getTreeStatus().name(), node));
        }
        experimentStats.add(Solution.ExperimentStatsRow.fromBranchTree(
                instance.getName(), result));

        return new Solution(
                instance, tours, objective, tours.size(),
                result.getCgIterations(), result.getTotalColumns(), totalTime,
                cutManager != null ? cutManager.getNumCuts() : 0,
                exploredNodes,
                optimal ? Solution.SolveStatus.BRANCH_AND_PRICE_OPTIMAL
                        : Solution.SolveStatus.INCOMPLETE_BRANCH_AND_PRICE,
                Double.isFinite(result.getCurrentRmpObjective())
                        ? result.getCurrentRmpObjective() : Double.NaN,
                lowerBound,
                result.getTreeStatus().name(),
                result.getOpenNodes(),
                result.getPrunedByBound(),
                result.getPrunedByInfeasibility(),
                result.getExactNodes(),
                result.getLimitedNodes(),
                result.getInfeasibleNodes(),
                result.getGlobalLowerBound(),
                result.getTerminationReason(),
                experimentStats
        );
    }

    /**
     * Extract integer solution from LP solution via heuristic rounding.
     */
    private List<Solution.PdpTour> extractIntegerSolution(ColumnGenerationSolver.CGResult cgResult) {
        List<Solution.PdpTour> tours = new ArrayList<>();
        double[] sol = cgResult.getSolution();
        List<Column> cols = cgResult.getColumns();

        if (sol != null) {
            int maxVehicles = instance.getNumVehicles();
            // Step 1: round columns with solution value > 0.5 (disjoint guard for safety)
            Set<Integer> covered = new HashSet<>();
            for (int k = 0; k < sol.length && k < cols.size(); k++) {
                if (sol[k] > 0.5) {
                    Column col = cols.get(k);
                    if (col.isArtificial()) continue;
                    if (col.getNodeSequence().length <= 2) continue;
                    if (!isDisjointFrom(col, covered)) continue;
                    if (tours.size() >= maxVehicles) break;
                    List<Integer> path = new ArrayList<>();
                    for (int n : col.getNodeSequence()) path.add(n);
                    double load = computeRouteLoad(path);
                    tours.add(new Solution.PdpTour(tours.size(), path, col.getCost(), load));
                    covered.addAll(col.getServedRequests());
                }
            }

            // Step 2: cover remaining requests with a greedy set-cover that only adds
            // columns DISJOINT from already-covered requests, so no request is served
            // more than once. Restart the scan after each addition.
            if (covered.size() < instance.getNumRequests()) {
                List<Column> sortedCols = new ArrayList<>(cols);
                sortedCols.sort(Comparator.comparingDouble(Column::getCost));
                boolean changed = true;
                while (changed && covered.size() < instance.getNumRequests()
                        && tours.size() < maxVehicles) {
                    changed = false;
                    for (Column col : sortedCols) {
                        if (col.isArtificial()) continue;
                        if (col.getNodeSequence().length <= 2) continue;
                        if (col.getServedRequests().isEmpty()) continue;
                        if (tours.size() >= maxVehicles) break;
                        if (isDisjointFrom(col, covered)) {
                            List<Integer> path = new ArrayList<>();
                            for (int n : col.getNodeSequence()) path.add(n);
                            double load = computeRouteLoad(path);
                            tours.add(new Solution.PdpTour(tours.size(), path, col.getCost(), load));
                            covered.addAll(col.getServedRequests());
                            changed = true;
                            break; // restart scan with updated coverage
                        }
                    }
                }
            }

            // Step 3: guaranteed fallback — any still-uncovered request gets its own
            // single-request column (always present in the initial column pool).
            if (covered.size() < instance.getNumRequests()) {
                for (int r = 0; r < instance.getNumRequests(); r++) {
                    if (!covered.contains(r)) {
                        if (tours.size() >= maxVehicles) break;
                        Column sc = findSingleRequestColumn(cols, r);
                        if (sc != null) {
                            List<Integer> path = new ArrayList<>();
                            for (int n : sc.getNodeSequence()) path.add(n);
                            double load = computeRouteLoad(path);
                            tours.add(new Solution.PdpTour(tours.size(), path, sc.getCost(), load));
                            covered.add(r);
                        }
                    }
                }
            }
        }

        return tours;
    }

    /** True iff none of the column's served requests are already covered. */
    private boolean isDisjointFrom(Column col, Set<Integer> covered) {
        for (int r : col.getServedRequestArray()) {
            if (covered.contains(r)) return false;
        }
        return true;
    }

    /** Find the single-request column for request r (node sequence len > 2, not artificial). */
    private Column findSingleRequestColumn(List<Column> cols, int r) {
        for (Column col : cols) {
            if (col.isArtificial()) continue;
            if (col.getNodeSequence().length <= 2) continue;
            Set<Integer> served = col.getServedRequests();
            if (served.size() == 1 && served.contains(r)) return col;
        }
        return null;
    }

    private double computeRouteLoad(List<Integer> path) {
        double maxLoad = 0, currentLoad = 0;
        for (int i = 1; i < path.size() - 1; i++) {
            Node node = instance.getNode(path.get(i));
            currentLoad += node.getLoad();
            maxLoad = Math.max(maxLoad, currentLoad);
        }
        return maxLoad;
    }

    private boolean isCompleteFeasibleTours(List<Solution.PdpTour> tours) {
        if (tours == null || tours.size() > instance.getNumVehicles()) return false;
        Set<Integer> pickups = new HashSet<>();
        Set<Integer> deliveries = new HashSet<>();
        for (Solution.PdpTour tour : tours) {
            if (!RouteChecker.isRouteFeasible(instance, tour.getNodeSequence())) return false;
            for (int node : tour.getNodeSequence()) {
                if (node <= 0 || node >= instance.getNumNodes() - 1) continue;
                if (instance.isPickup(node)) {
                    if (!pickups.add(instance.getRequestId(node))) return false;
                } else if (instance.isDelivery(node)) {
                    if (!deliveries.add(instance.getRequestId(node))) return false;
                }
            }
        }
        return pickups.size() == instance.getNumRequests()
                && deliveries.size() == instance.getNumRequests()
                && pickups.equals(deliveries);
    }

    public Solution getSolution() { return solution; }
    public double getBestObjective() { return bestObjective; }
    public int getExploredNodes() { return exploredNodes; }
    public ColumnGenerationSolver.CGResult getLastCGResult() { return lastCGResult; }
}
