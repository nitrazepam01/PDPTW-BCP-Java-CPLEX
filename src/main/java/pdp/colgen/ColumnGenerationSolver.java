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
    private boolean useNGRoutes;
    private int ngKSize;
    private boolean enableBranching;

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
    }

    public void setEnableCuts(boolean val) { this.enableCuts = val; }

    public void setUseNGRoutes(boolean val) { this.useNGRoutes = val; }

    public void setNgKSize(int k) { this.ngKSize = k; }

    public void setBranchingRules(List<BranchingRule> rules) {
        this.branchingRules = rules != null ? new ArrayList<>(rules) : new ArrayList<>();
        this.enableBranching = !this.branchingRules.isEmpty();
        master.setBranchingRules(this.branchingRules);
        pricingSolver.setBranchingRules(this.branchingRules);
    }

    public void addExistingColumn(Column col) {
        // Artificial columns all share the [depot, depot] sequence with the empty
        // route, so they must never be de-duplicated against it (each covers a
        // distinct request).  Real routes are de-duplicated by their node sequence.
        if (!col.isArtificial()) {
            for (Column existing : columns) {
                if (Arrays.equals(existing.getNodeSequence(), col.getNodeSequence())) {
                    return;
                }
            }
        }
        columns.add(col);
        master.addColumn(col);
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
        boolean improved = true;
        final int maxIterations = Integer.getInteger("pdp.cg.maxIterations", 500);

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

        while (improved && iterationCount < maxIterations) {
            iterationCount++;

            // === Step 1: Solve RMP ===
            double rmpValue = master.solve();
            if (Double.isNaN(rmpValue) || Double.isInfinite(rmpValue)) {
                System.out.printf("  Iter %d: RMP infeasible%n", iterationCount);
                break;
            }

            // === Step 2: Get duals and feed pricing ===
            double[] requestDuals = master.getRequestDuals();
            double fleetDual = master.getFleetDual();
            pricingSolver.setDualPrices(requestDuals, fleetDual);
            pricingSolver.setCuts(master.getActiveCuts());

            // === Step 3: Solve pricing subproblem ===
            List<BidirectionalLabelingSolver.PricingRoute> newRoutes = pricingSolver.solvePricing();
            pricingCallCount++;

            // === Step 4: Add negative reduced cost columns ===
            improved = false;
            for (BidirectionalLabelingSolver.PricingRoute route : newRoutes) {
                if (route.reducedCost < -1e-6) {
                    Column col = new Column(nextColumnId++, route.nodes, route.cost, route.reducedCost, instance);
                    addExistingColumn(col);
                    improved = true;
                }
            }

            System.out.printf("  CG Iter %d: RMP=%.4f, pricing returned %d routes (%d columns)%n",
                    iterationCount, rmpValue, newRoutes.size(), columns.size());

            // === Step 5: Cut separation (each iteration; also when artificial columns remain) ===
            if (enableCuts && cutManager != null) {
                separateAndAddCuts();
            }
        }

        double totalTime = (System.currentTimeMillis() - startTime) / 1000.0;

        // Final cut separation
        if (enableCuts && cutManager != null) {
            separateAndAddCuts();
        }

        double[] sol = master.getSolution();

        warnIfArtificialColumnsRemain(columns, sol);

        master.dispose();

        return new CGResult(
                master.getObjectiveValue(),
                iterationCount,
                totalTime,
                columns,
                sol,
                master.getDualPrices(),
                cutManager,
                pricingCallCount
        );
    }

    /**
     * Separate violated SR cuts from the current fractional solution.
     */
    private void separateAndAddCuts() {
        if (cutManager == null) return;

        double[] sol = master.getSolution();
        List<SubsetRowCut> newCuts = cutManager.separateCuts(columns, sol);

        if (!newCuts.isEmpty()) {
            master.addCuts(newCuts);
            System.out.printf("  [Cuts] Added %d SR cuts (total: %d)%n",
                    newCuts.size(), cutManager.getNumCuts());
        }
    }

    // === Query ===

    private static void warnIfArtificialColumnsRemain(List<Column> columns, double[] sol) {
        if (sol == null || columns == null) return;
        int count = 0;
        for (int k = 0; k < sol.length && k < columns.size(); k++) {
            if (columns.get(k).isArtificial() && sol[k] > 0.5) count++;
        }
        if (count > 0) {
            System.out.printf("[WARN] CG incomplete: %d artificial columns remain; LP bound may be invalid%n", count);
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

        public CGResult(double obj, int iter, double time,
                        List<Column> cols, double[] sol,
                        double[] duals, CutManager cm, int pricingCalls) {
            this.objectiveValue = obj;
            this.iterations = iter;
            this.solveTime = time;
            this.columns = cols;
            this.solution = sol;
            this.dualPrices = duals;
            this.cutManager = cm;
            this.pricingCalls = pricingCalls;
        }

        public double getObjectiveValue() { return objectiveValue; }
        public int getIterations() { return iterations; }
        public double getSolveTime() { return solveTime; }
        public List<Column> getColumns() { return columns; }
        public double[] getSolution() { return solution; }
        public double[] getDualPrices() { return dualPrices; }
        public CutManager getCutManager() { return cutManager; }
        public int getPricingCalls() { return pricingCalls; }
    }
}
