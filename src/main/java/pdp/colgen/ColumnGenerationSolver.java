package pdp.colgen;

import pdp.data.PDPTWInstance;
import pdp.labeling.*;
import pdp.cuts.*;
import pdp.branching.BranchingRule;

import java.util.*;

/**
 * Column Generation solver for PDPTW.
 *
 * Manages the Restricted Master Problem (RMP), the bidirectional-labeling
 * pricing subproblem, Subset-Row cuts (Section 4.2) and branching constraints
 * (Section 5).
 *
 * Each iteration:
 *   1. Solve the RMP (CPLEX if available, otherwise the fallback two-phase LP).
 *   2. Extract the duals (request duals pi, fleet dual mu, cut duals sigma).
 *   3. Run the pricing subproblem with those duals -> negative-reduced-cost routes.
 *   4. Add the new routes as columns.
 *   5. Periodically separate violated SR cuts.
 */
public class ColumnGenerationSolver {

    private static final double ARTIFICIAL_TOL = 1e-7;
    // Certified by Verify --tiny-oracle for forward-only, backward-only, full
    // and static elementary pricing without cuts, NG or branching rows.
    private static final boolean PRICING_CORRECTNESS_CERTIFIED = true;

    private final PDPTWInstance instance;
    private final BidirectionalLabelingSolver pricingSolver;
    private final MasterProblem master;

    // NG-route manager (optional; null = elementary labeling)
    private NGRouteManager ngManager;

    // Cut manager
    private CutManager cutManager;

    // Branching rules from B&P
    private List<BranchingRule> branchingRules;

    // Current columns
    private final List<Column> columns;
    private int nextColumnId;

    // Statistics
    private int iterationCount;
    private int pricingCallCount;

    // Configuration
    private boolean enableCuts;
    private boolean enableRobustSeparation;
    private boolean useNGRoutes;
    private int ngKSize;
    private boolean enableBranching;

    public enum CGStatus {
        PRICING_COMPLETE,
        LP_OPTIMAL,
        PRICING_LIMITED,
        ITERATION_LIMIT,
        RMP_INFEASIBLE,
        NUMERICAL_ERROR
    }

    public ColumnGenerationSolver(PDPTWInstance instance) {
        this(instance, null);
    }

    public ColumnGenerationSolver(PDPTWInstance instance, Object branchAndPrice) {
        this.instance = instance;
        this.pricingSolver = new BidirectionalLabelingSolver(instance);
        this.master = new MasterProblem(instance);
        this.columns = new ArrayList<>();
        this.nextColumnId = 0;
        this.iterationCount = 0;
        this.pricingCallCount = 0;
        this.enableCuts = true;
        this.enableRobustSeparation = false;
        this.useNGRoutes = true;    // NG relaxation (Section 4.1) for tractability
        this.ngKSize = 6;
        this.enableBranching = false;
        this.branchingRules = new ArrayList<>();

        initializeColumns();
    }

    // === Configuration setters ===

    public void setCutManager(CutManager cm) {
        this.cutManager = cm;
        this.enableCuts = (cm != null);
        if (cm != null) {
            master.addRobustRows(cm.getRobustRows());
            master.addCuts(cm.getCuts());
            pricingSolver.setRobustRows(master.getActiveRobustRows());
            pricingSolver.setCuts(master.getActiveCuts());
        } else {
            pricingSolver.setRobustRows(Collections.emptyList());
            pricingSolver.setCuts(Collections.emptyList());
        }
    }

    public void setEnableCuts(boolean val) { this.enableCuts = val; }

    public void setEnableRobustSeparation(boolean val) { this.enableRobustSeparation = val; }

    public void setUseNGRoutes(boolean val) { this.useNGRoutes = val; }

    public void setNgKSize(int k) { this.ngKSize = k; }

    public void setBranchingRules(List<BranchingRule> rules) {
        this.branchingRules = rules != null ? new ArrayList<>(rules) : new ArrayList<>();
        this.enableBranching = !this.branchingRules.isEmpty();
        master.setBranchingRules(this.branchingRules);
        pricingSolver.setBranchingRules(this.branchingRules);
    }

    public void setPricingStrategy(BidirectionalLabelingSolver.PricingStrategy strategy) {
        pricingSolver.setPricingStrategy(strategy);
    }

    public boolean addExistingColumn(Column col) {
        nextColumnId = Math.max(nextColumnId, col.getId() + 1);
        // Artificial columns all share the [depot, depot] sequence with the empty
        // route, so deduplicate them by their covered request.  Real routes are
        // de-duplicated by node sequence.
        for (Column existing : columns) {
            if (col.isArtificial()) {
                if (existing.isArtificial()
                        && existing.getServedRequests().equals(col.getServedRequests())) {
                    return false;
                }
            } else if (!existing.isArtificial()) {
                if (Arrays.equals(existing.getNodeSequence(), col.getNodeSequence())) {
                    return false;
                }
            }
        }
        columns.add(col);
        master.addColumn(col);
        return true;
    }

    // === Initialization ===

    private void initializeColumns() {
        int numReq = instance.getNumRequests();

        // Empty route
        int[] emptyRoute = new int[]{instance.getStartDepotIndex(), instance.getEndDepotIndex()};
        double emptyCost = instance.getTravelTime(instance.getStartDepotIndex(), instance.getEndDepotIndex());
        addExistingColumn(new Column(nextColumnId++, emptyRoute, emptyCost, 0, instance));

        // Single-request routes (feasibility guarantee)
        for (int r = 0; r < numReq; r++) {
            int pickup = instance.getPickupIndex(r);
            int delivery = instance.getDeliveryIndex(r);
            int[] route = new int[]{instance.getStartDepotIndex(), pickup, delivery, instance.getEndDepotIndex()};
            double cost = instance.getTravelTime(instance.getStartDepotIndex(), pickup)
                    + instance.getTravelTime(pickup, delivery)
                    + instance.getTravelTime(delivery, instance.getEndDepotIndex());
            addExistingColumn(new Column(nextColumnId++, route, cost, 0, instance));
        }

        // Artificial columns (one per request): huge penalty, consume no vehicle.
        // These keep the RMP feasible even when the fleet limit is smaller than
        // the number of requests, and are driven out as real routes are priced in.
        final double ARTIFICIAL_PENALTY = 1.0e7;
        for (int r = 0; r < numReq; r++) {
            addExistingColumn(new Column(nextColumnId++, r, ARTIFICIAL_PENALTY, instance));
        }

        System.out.printf("[Init] Total initial columns: %d (1 empty + %d single-request + %d artificial)%n",
                columns.size(), numReq, numReq);
    }

    // === Main solve loop ===

    public CGResult solve() {
        long startTime = System.currentTimeMillis();
        final int maxIterations = Integer.getInteger("pdp.cg.maxIterations", 500);
        iterationCount = 0;
        pricingCallCount = 0;
        CGStatus status = null;
        String terminationDetail = "";
        BidirectionalLabelingSolver.PricingResult lastPricingResult = null;

        // Configure NG-route manager.  The NG relaxation only helps on large
        // instances: when numRequests is small (<= 2*ngKSize) the neighbourhood
        // would cover (almost) all requests, degenerating to single-request
        // routes and a useless bound.  In that case fall back to elementary
        // labeling, which is exact and tractable for small instances.
        boolean ngEffective = useNGRoutes && instance.getNumRequests() > 2 * ngKSize;
        if (ngEffective) {
            if (ngManager == null) ngManager = new NGRouteManager(instance, ngKSize);
        } else {
            ngManager = null;
        }
        pricingSolver.setNgManager(ngManager);

        // Configure cut manager on the pricing solver
        pricingSolver.setCuts(cutManager != null ? cutManager.getCuts() : new ArrayList<>());
        pricingSolver.setRobustRows(cutManager != null
                ? cutManager.getRobustRows() : new ArrayList<>());

        while (iterationCount < maxIterations) {
            iterationCount++;

            // === Step 1: Solve RMP ===
            double rmpValue = master.solve();
            if (Double.isNaN(rmpValue) || Double.isInfinite(rmpValue)) {
                System.out.printf("  Iter %d: RMP infeasible%n", iterationCount);
                status = CGStatus.RMP_INFEASIBLE;
                terminationDetail = "RMP solve did not produce a feasible finite solution";
                break;
            }
            if (!master.isSolutionCurrent()) {
                status = CGStatus.NUMERICAL_ERROR;
                terminationDetail = "RMP backend returned without a current model solution";
                break;
            }

            // === Step 2: Separate cuts from this exact RMP version ===
            if (enableCuts && cutManager != null
                    && master.getPositiveRobustArtificialMass() <= ARTIFICIAL_TOL) {
                if (enableRobustSeparation) {
                    int robustRowsAdded = separateAndAddRobustCuts();
                    if (robustRowsAdded > 0) {
                        System.out.printf("  CG Iter %d: RMP=%.4f, added %d rounded-capacity "
                                        + "rows; re-solving model v%d%n",
                                iterationCount, rmpValue, robustRowsAdded,
                                master.getModelVersion());
                        pricingSolver.setRobustRows(master.getActiveRobustRows());
                        continue;
                    }
                    int twoPathRowsAdded = separateAndAddTwoPathCuts();
                    if (twoPathRowsAdded > 0) {
                        System.out.printf("  CG Iter %d: RMP=%.4f, added %d two-path "
                                        + "rows; re-solving model v%d%n",
                                iterationCount, rmpValue, twoPathRowsAdded,
                                master.getModelVersion());
                        pricingSolver.setRobustRows(master.getActiveRobustRows());
                        continue;
                    }
                }
                int robustRowsAdded = master.addRobustRows(cutManager.getRobustRows());
                if (robustRowsAdded > 0) {
                    pricingSolver.setRobustRows(master.getActiveRobustRows());
                    System.out.printf("  CG Iter %d: RMP=%.4f, added %d robust rows; "
                                    + "re-solving model v%d%n",
                            iterationCount, rmpValue, robustRowsAdded, master.getModelVersion());
                    continue;
                }
                int cutsAdded = separateAndAddCuts();
                if (cutsAdded > 0) {
                    System.out.printf("  CG Iter %d: RMP=%.4f, added %d cuts; re-solving model v%d%n",
                            iterationCount, rmpValue, cutsAdded, master.getModelVersion());
                    continue;
                }
            }

            // === Step 3: Get current duals and feed pricing ===
            double[] requestDuals = master.getRequestDuals();
            double fleetDual = master.getFleetDual();
            pricingSolver.setDualPrices(requestDuals, fleetDual);
            pricingSolver.setBranchingRules(branchingRules);
            pricingSolver.setBranchingDuals(master.getBranchDuals());
            pricingSolver.setCuts(master.getActiveCuts());

            // === Step 4: Solve pricing subproblem ===
            int auditMismatchBefore = BidirectionalLabelingSolver.auditMismatchCount;
            lastPricingResult = pricingSolver.solvePricing();
            pricingCallCount++;
            if (BidirectionalLabelingSolver.auditMismatchCount > auditMismatchBefore) {
                status = CGStatus.NUMERICAL_ERROR;
                terminationDetail = "Reduced-cost audit mismatch occurred during pricing";
                System.err.printf("  [CG] pricing audit failed: %d new mismatch(es)%n",
                        BidirectionalLabelingSolver.auditMismatchCount - auditMismatchBefore);
                break;
            }

            // === Step 5: Add only genuinely new negative reduced cost columns ===
            int insertedColumns = 0;
            int duplicateColumns = 0;
            for (BidirectionalLabelingSolver.PricingRoute route : lastPricingResult.getRoutes()) {
                if (route.reducedCost
                        < -BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE) {
                    Column col = new Column(nextColumnId, route.nodes, route.cost,
                            route.reducedCost, instance);
                    if (addExistingColumn(col)) {
                        insertedColumns++;
                    } else {
                        duplicateColumns++;
                    }
                }
            }

            System.out.printf("  CG Iter %d: RMP=%.4f, strategy=%s pricing=%s exhaustive=%b "
                            + "routes=%d inserted=%d duplicates=%d (columns=%d, model=%d/%d)%n",
                    iterationCount, rmpValue,
                    lastPricingResult.getStats().getPricingStrategy(),
                    lastPricingResult.getTermination(),
                    lastPricingResult.isExhaustive(), lastPricingResult.getRoutes().size(),
                    insertedColumns, duplicateColumns, columns.size(),
                    master.getModelVersion(), master.getSolvedVersion());

            if (insertedColumns > 0) {
                continue;
            }

            if (lastPricingResult.isNegativeColumnFound()) {
                if (lastPricingResult.getStats().isRouteReturnLimitApplied()) {
                    status = CGStatus.PRICING_LIMITED;
                    terminationDetail = "Returned-route cap hid unreturned negative columns after all returned routes duplicated";
                } else if (lastPricingResult.isExhaustive()) {
                    status = CGStatus.NUMERICAL_ERROR;
                    terminationDetail = "Pricing found only duplicate negative reduced-cost columns";
                } else {
                    status = CGStatus.PRICING_LIMITED;
                    terminationDetail = "Incomplete pricing found no insertable new negative column";
                }
                break;
            }

            if (lastPricingResult.isExhaustive()) {
                if (master.getPositiveRobustArtificialMass() > ARTIFICIAL_TOL) {
                    status = CGStatus.RMP_INFEASIBLE;
                    terminationDetail = "Exhaustive pricing could not eliminate robust-row Phase-I artificials";
                } else {
                    status = CGStatus.PRICING_COMPLETE;
                    terminationDetail = "Elementary pricing completed with no reduced cost below tolerance";
                }
            } else {
                status = CGStatus.PRICING_LIMITED;
                terminationDetail = "Pricing stopped before an exhaustive no-negative-column proof";
            }
            break;
        }

        if (status == null) {
            status = CGStatus.ITERATION_LIMIT;
            terminationDetail = "Column-generation iteration limit reached";
        }

        // A limit may be reached immediately after inserting columns or cuts.
        // Synchronise the final primal/dual arrays with the final model version,
        // while preserving the non-optimal termination status.
        if (status != CGStatus.RMP_INFEASIBLE && !master.isSolutionCurrent()) {
            double finalRmpValue = master.solve();
            if (Double.isNaN(finalRmpValue) || Double.isInfinite(finalRmpValue)
                    || !master.isSolutionCurrent()) {
                status = CGStatus.RMP_INFEASIBLE;
                terminationDetail = "Final RMP synchronisation solve failed";
            } else {
                System.out.printf("  [CG] final RMP synchronised at model v%d: %.4f%n",
                        master.getModelVersion(), finalRmpValue);
            }
        }

        double totalTime = (System.currentTimeMillis() - startTime) / 1000.0;
        double objective = Double.NaN;
        double[] sol = null;
        double[] duals = new double[0];
        long modelVersion = master.getModelVersion();
        long solvedVersion = master.getSolvedVersion();
        if (master.isSolutionCurrent()) {
            objective = master.getObjectiveValue();
            sol = master.getSolution();
            duals = master.getDualPrices();
        }

        warnIfArtificialColumnsRemain(columns, sol);
        int positiveArtificialColumns = countPositiveArtificialColumns(columns, sol);
        double positiveArtificialMass = sumPositiveArtificialMass(columns, sol);
        int positiveRobustArtificialRows = master.isSolutionCurrent()
                ? master.getPositiveRobustArtificialCount() : 0;
        double positiveRobustArtificialMass = master.isSolutionCurrent()
                ? master.getPositiveRobustArtificialMass() : 0.0;
        warnIfRobustArtificialsRemain(
                positiveRobustArtificialRows, positiveRobustArtificialMass);
        boolean lowerBoundProven = PRICING_CORRECTNESS_CERTIFIED
                && status == CGStatus.PRICING_COMPLETE
                && positiveArtificialMass <= ARTIFICIAL_TOL
                && positiveRobustArtificialMass <= ARTIFICIAL_TOL
                && branchingRules.stream().allMatch(BranchingRule::supportsPricingDual)
                && ngManager == null
                && master.getActiveRobustRows().isEmpty()
                && master.getActiveCuts().isEmpty();
        double lowerBoundValue = Double.NaN;
        if (lowerBoundProven) {
            lowerBoundValue = objective - instance.getNumVehicles()
                    * BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE;
            status = CGStatus.LP_OPTIMAL;
            terminationDetail = "Certified elementary pricing completed within reduced-cost tolerance";
        }

        master.dispose();

        return new CGResult(
                objective,
                iterationCount,
                totalTime,
                columns,
                sol,
                duals,
                cutManager,
                pricingCallCount,
                status,
                terminationDetail,
                lastPricingResult,
                modelVersion,
                solvedVersion,
                positiveArtificialColumns,
                positiveArtificialMass,
                positiveRobustArtificialRows,
                positiveRobustArtificialMass,
                lowerBoundProven,
                lowerBoundValue
        );
    }

    /**
     * Separate violated SR cuts from the current fractional solution.
     */
    private int separateAndAddCuts() {
        if (cutManager == null) return 0;

        double[] sol = master.getSolution();
        List<SubsetRowCut> newCuts = cutManager.separateCuts(columns, sol);

        if (!newCuts.isEmpty()) {
            int added = master.addCuts(newCuts);
            if (added > 0) {
                System.out.printf("  [Cuts] Added %d SR cuts (total: %d)%n",
                        added, cutManager.getNumCuts());
            }
            return added;
        }
        return 0;
    }

    private int separateAndAddRobustCuts() {
        if (cutManager == null) return 0;
        double[] sol = master.getSolution();
        List<CutManager.RobustRow> newRows =
                cutManager.separateRoundedCapacityCuts(columns, sol);
        if (newRows.isEmpty()) return 0;
        return master.addRobustRows(newRows);
    }

    private int separateAndAddTwoPathCuts() {
        if (cutManager == null) return 0;
        double[] sol = master.getSolution();
        List<CutManager.RobustRow> newRows =
                cutManager.separateTwoPathCuts(columns, sol);
        if (newRows.isEmpty()) return 0;
        return master.addRobustRows(newRows);
    }

    // === Query ===

    private static void warnIfArtificialColumnsRemain(List<Column> columns, double[] sol) {
        if (sol == null || columns == null) return;
        int count = 0;
        double mass = 0.0;
        for (int k = 0; k < sol.length && k < columns.size(); k++) {
            if (columns.get(k).isArtificial() && sol[k] > ARTIFICIAL_TOL) {
                count++;
                mass += sol[k];
            }
        }
        if (count > 0) {
            System.out.printf("[WARN] CG incomplete: %d positive artificial columns "
                    + "(mass=%.9g) remain; LP bound is not proven%n", count, mass);
        }
    }

    private static int countPositiveArtificialColumns(List<Column> columns, double[] sol) {
        if (sol == null || columns == null) return 0;
        int count = 0;
        for (int k = 0; k < sol.length && k < columns.size(); k++) {
            if (columns.get(k).isArtificial() && sol[k] > ARTIFICIAL_TOL) count++;
        }
        return count;
    }

    private static double sumPositiveArtificialMass(List<Column> columns, double[] sol) {
        if (sol == null || columns == null) return 0.0;
        double mass = 0.0;
        for (int k = 0; k < sol.length && k < columns.size(); k++) {
            if (columns.get(k).isArtificial() && sol[k] > ARTIFICIAL_TOL) {
                mass += sol[k];
            }
        }
        return mass;
    }

    private static void warnIfRobustArtificialsRemain(int count, double mass) {
        if (count > 0) {
            System.out.printf("[WARN] CG incomplete: %d positive robust-row Phase-I variables "
                    + "(mass=%.9g) remain%n", count, mass);
        }
    }

    public List<Column> getColumns() { return columns; }
    public MasterProblem getMaster() { return master; }

    // === Result class ===

    public static class CGResult {
        private final double objectiveValue;
        private final int iterations;
        private final double solveTime;
        private final List<Column> columns;
        private final double[] solution;
        private final double[] dualPrices;
        private final CutManager cutManager;
        private final int pricingCalls;
        private final CGStatus status;
        private final String terminationDetail;
        private final BidirectionalLabelingSolver.PricingResult lastPricingResult;
        private final long modelVersion;
        private final long solvedVersion;
        private final int positiveArtificialColumns;
        private final double positiveArtificialMass;
        private final int positiveRobustArtificialRows;
        private final double positiveRobustArtificialMass;
        private final boolean lowerBoundProven;
        private final double lowerBoundValue;

        public CGResult(double obj, int iter, double time,
                        List<Column> cols, double[] sol,
                        double[] duals, CutManager cm, int pricingCalls,
                        CGStatus status, String terminationDetail,
                        BidirectionalLabelingSolver.PricingResult lastPricingResult,
                        long modelVersion, long solvedVersion,
                        int positiveArtificialColumns, double positiveArtificialMass,
                        int positiveRobustArtificialRows, double positiveRobustArtificialMass,
                        boolean lowerBoundProven, double lowerBoundValue) {
            this.objectiveValue = obj;
            this.iterations = iter;
            this.solveTime = time;
            this.columns = Collections.unmodifiableList(new ArrayList<>(cols));
            this.solution = sol != null ? sol.clone() : null;
            this.dualPrices = duals != null ? duals.clone() : new double[0];
            this.cutManager = cm;
            this.pricingCalls = pricingCalls;
            this.status = status;
            this.terminationDetail = terminationDetail;
            this.lastPricingResult = lastPricingResult;
            this.modelVersion = modelVersion;
            this.solvedVersion = solvedVersion;
            this.positiveArtificialColumns = positiveArtificialColumns;
            this.positiveArtificialMass = positiveArtificialMass;
            this.positiveRobustArtificialRows = positiveRobustArtificialRows;
            this.positiveRobustArtificialMass = positiveRobustArtificialMass;
            this.lowerBoundProven = lowerBoundProven;
            this.lowerBoundValue = lowerBoundProven ? lowerBoundValue : Double.NaN;
        }

        public double getObjectiveValue() { return objectiveValue; }
        public int getIterations() { return iterations; }
        public double getSolveTime() { return solveTime; }
        public List<Column> getColumns() { return columns; }
        public double[] getSolution() { return solution != null ? solution.clone() : null; }
        public double[] getDualPrices() { return dualPrices.clone(); }
        public CutManager getCutManager() { return cutManager; }
        public int getPricingCalls() { return pricingCalls; }
        public CGStatus getStatus() { return status; }
        public String getTerminationDetail() { return terminationDetail; }
        public BidirectionalLabelingSolver.PricingResult getLastPricingResult() {
            return lastPricingResult;
        }
        public long getModelVersion() { return modelVersion; }
        public long getSolvedVersion() { return solvedVersion; }
        public boolean hasCurrentRmpSolution() {
            return solution != null && modelVersion == solvedVersion;
        }
        public int getPositiveArtificialColumns() { return positiveArtificialColumns; }
        public double getPositiveArtificialMass() { return positiveArtificialMass; }
        public int getPositiveRobustArtificialRows() { return positiveRobustArtificialRows; }
        public double getPositiveRobustArtificialMass() { return positiveRobustArtificialMass; }
        public boolean isLowerBoundProven() { return lowerBoundProven; }
        public double getLowerBoundValue() { return lowerBoundValue; }
    }
}
