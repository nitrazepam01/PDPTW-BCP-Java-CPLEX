package pdp.colgen;

import pdp.data.PDPTWInstance;
import pdp.labeling.*;
import pdp.cuts.*;
import pdp.branching.BranchingRule;
import pdp.solver.RouteChecker;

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
    private boolean allowNewCutSeparation;
    private boolean enableRobustSeparation;
    private boolean useNGRoutes;
    private int ngKSize;
    private boolean enableBranching;
    private boolean enableHeuristicPricing;
    private int heuristicArcLimit;

    public enum CGStatus {
        PRICING_COMPLETE,
        LP_OPTIMAL,
        PRICING_LIMITED,
        ITERATION_LIMIT,
        RMP_INFEASIBLE,
        NUMERICAL_ERROR
    }

    public enum InfeasibilityProof {
        NONE,
        EXHAUSTIVE_PHASE_ONE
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
        this.allowNewCutSeparation = true;
        this.enableRobustSeparation = false;
        this.useNGRoutes = true;    // NG relaxation (Section 4.1) for tractability
        this.ngKSize = 6;
        this.enableBranching = false;
        this.enableHeuristicPricing = Boolean.getBoolean("pdp.pricing.heuristic.enabled");
        this.heuristicArcLimit = Integer.getInteger(
                "pdp.pricing.heuristic.maxArcsPerNode", 8);
        this.branchingRules = new ArrayList<>();

        initializeColumns();
    }

    // === Configuration setters ===

    public void setCutManager(CutManager cm) {
        this.cutManager = cm;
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

    public void setEnableCuts(boolean val) {
        this.allowNewCutSeparation = val;
    }

    /**
     * Control only the creation of new cut rows. Rows already installed through
     * {@link #setCutManager(CutManager)} remain active in the master and pricing.
     */
    public void setAllowNewCutSeparation(boolean val) {
        this.allowNewCutSeparation = val;
    }

    public void setEnableRobustSeparation(boolean val) { this.enableRobustSeparation = val; }

    public void setUseNGRoutes(boolean val) { this.useNGRoutes = val; }

    public void setNgKSize(int k) { this.ngKSize = k; }

    public void setEnableHeuristicPricing(boolean val) { this.enableHeuristicPricing = val; }

    public void setHeuristicArcLimit(int limit) {
        this.heuristicArcLimit = Math.max(0, limit);
    }

    public void setHeuristicIgnoreOpen(boolean enabled) {
        pricingSolver.setHeuristicIgnoreOpen(enabled);
    }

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

        // Feasible single-request routes. Artificial columns, not unchecked
        // node sequences, provide the initial feasibility guarantee.
        int feasibleSingles = 0;
        for (int r = 0; r < numReq; r++) {
            int pickup = instance.getPickupIndex(r);
            int delivery = instance.getDeliveryIndex(r);
            int[] route = new int[]{instance.getStartDepotIndex(), pickup, delivery, instance.getEndDepotIndex()};
            double cost = instance.getTravelTime(instance.getStartDepotIndex(), pickup)
                    + instance.getTravelTime(pickup, delivery)
                    + instance.getTravelTime(delivery, instance.getEndDepotIndex())
                    + instance.getVehicleFixedCost();
            List<Integer> routeNodes = Arrays.stream(route).boxed().toList();
            if (RouteChecker.isRouteFeasible(instance, routeNodes)) {
                addExistingColumn(new Column(nextColumnId++, route, cost, 0, instance));
                feasibleSingles++;
            }
        }

        // Artificial columns (one per request): huge penalty, consume no vehicle.
        // These keep the RMP feasible even when the fleet limit is smaller than
        // the number of requests, and are driven out as real routes are priced in.
        final double ARTIFICIAL_PENALTY = 1.0e7;
        for (int r = 0; r < numReq; r++) {
            addExistingColumn(new Column(nextColumnId++, r, ARTIFICIAL_PENALTY, instance));
        }

        System.out.printf("[Init] Total initial columns: %d (%d feasible single-request + %d artificial)%n",
                columns.size(), feasibleSingles, numReq);
    }

    // === Main solve loop ===

    public CGResult solve() {
        long startTime = System.currentTimeMillis();
        final int maxIterations = Integer.getInteger("pdp.cg.maxIterations", 500);
        iterationCount = 0;
        pricingCallCount = 0;
        MutablePricingAggregate pricingAggregate = new MutablePricingAggregate();
        CGStatus status = null;
        InfeasibilityProof infeasibilityProof = InfeasibilityProof.NONE;
        String terminationDetail = "";
        BidirectionalLabelingSolver.PricingResult lastPricingResult = null;
        BidirectionalLabelingSolver.PricingResult lastHeuristicPricingResult = null;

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
                System.out.printf("  Iter %d: RMP solve failed%n", iterationCount);
                status = CGStatus.NUMERICAL_ERROR;
                terminationDetail = "RMP solve did not produce a current finite Phase-I/II solution";
                break;
            }
            if (!master.isSolutionCurrent()) {
                status = CGStatus.NUMERICAL_ERROR;
                terminationDetail = "RMP backend returned without a current model solution";
                break;
            }
            boolean phaseOneIteration = master.isPhaseOneActive();
            // Pricing snapshots certify one exact solved RMP version only.
            lastPricingResult = null;
            lastHeuristicPricingResult = null;

            // === Step 2: Separate cuts from this exact RMP version ===
            if (allowNewCutSeparation && cutManager != null && !phaseOneIteration) {
                if (enableRobustSeparation) {
                    int robustRowsAdded = separateAndAddRobustCuts();
                    if (robustRowsAdded > 0) {
                        pricingAggregate.recordRciRows(robustRowsAdded);
                        System.out.printf("  CG Iter %d: RMP=%.4f, added %d rounded-capacity "
                                        + "rows; re-solving model v%d%n",
                                iterationCount, rmpValue, robustRowsAdded,
                                master.getModelVersion());
                        pricingSolver.setRobustRows(master.getActiveRobustRows());
                        continue;
                    }
                    int twoPathRowsAdded = separateAndAddTwoPathCuts();
                    if (twoPathRowsAdded > 0) {
                        pricingAggregate.recordTwoPathRows(twoPathRowsAdded);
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
                    pricingAggregate.recordSrRows(cutsAdded);
                    System.out.printf("  CG Iter %d: RMP=%.4f, added %d cuts; re-solving model v%d%n",
                            iterationCount, rmpValue, cutsAdded, master.getModelVersion());
                    continue;
                }
            }

            // === Step 3: Get current duals and feed pricing ===
            double[] requestDuals = master.getRequestDuals();
            double fleetDual = master.getFleetDual();
            pricingSolver.setPhaseOneMode(phaseOneIteration);
            pricingSolver.setDualPrices(requestDuals, fleetDual);
            pricingSolver.setBranchingRules(branchingRules);
            pricingSolver.setBranchingDuals(master.getBranchDuals());
            pricingSolver.setCuts(master.getActiveCuts());

            // === Step 4a: Heuristic arc-reduced pricing (column generation only) ===
            if (enableHeuristicPricing && !phaseOneIteration) {
                int heuristicAuditBefore = BidirectionalLabelingSolver.auditMismatchCount;
                lastHeuristicPricingResult = pricingSolver.solvePricing(
                        BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED,
                        master.getSolvedVersion(), heuristicArcLimit);
                pricingAggregate.recordHeuristicPricing(lastHeuristicPricingResult);
                if (BidirectionalLabelingSolver.auditMismatchCount > heuristicAuditBefore) {
                    status = CGStatus.NUMERICAL_ERROR;
                    terminationDetail = "Reduced-cost audit mismatch occurred during heuristic pricing";
                    System.err.printf("  [CG] heuristic pricing audit failed: %d new mismatch(es)%n",
                            BidirectionalLabelingSolver.auditMismatchCount - heuristicAuditBefore);
                    break;
                }
                PricingInsertion heuristicInsertion = insertPricingRoutes(
                        lastHeuristicPricingResult);
                pricingAggregate.recordHeuristicColumns(heuristicInsertion.inserted(),
                        heuristicInsertion.duplicates());
                BidirectionalLabelingSolver.PricingStats heuristicStats =
                        lastHeuristicPricingResult.getStats();
                System.out.printf("  CG Iter %d: phase=II RMP=%.4f, pass=%s strategy=%s "
                                + "pricing=%s exhaustive=%b arcs=%d/%d,%d/%d routes=%d "
                                + "inserted=%d duplicates=%d (columns=%d, model=%d/%d)%n",
                        iterationCount, rmpValue,
                        lastHeuristicPricingResult.getPricingPass(),
                        heuristicStats.getPricingStrategy(),
                        lastHeuristicPricingResult.getTermination(),
                        lastHeuristicPricingResult.isExhaustive(),
                        heuristicStats.getHeuristicForwardRetainedArcs(),
                        heuristicStats.getHeuristicForwardCandidateArcs(),
                        heuristicStats.getHeuristicBackwardRetainedArcs(),
                        heuristicStats.getHeuristicBackwardCandidateArcs(),
                        lastHeuristicPricingResult.getRoutes().size(),
                        heuristicInsertion.inserted(), heuristicInsertion.duplicates(),
                        columns.size(), master.getModelVersion(), master.getSolvedVersion());
                if (heuristicInsertion.inserted() > 0) {
                    lastHeuristicPricingResult = null;
                    continue;
                }
            }

            // === Step 4b: Unrestricted exact pricing and proof state ===
            int auditMismatchBefore = BidirectionalLabelingSolver.auditMismatchCount;
            lastPricingResult = pricingSolver.solvePricing(
                    BidirectionalLabelingSolver.PricingPass.EXACT_UNRESTRICTED,
                    master.getSolvedVersion(), 0);
            pricingCallCount++;
            pricingAggregate.recordPricing(lastPricingResult, phaseOneIteration);
            if (BidirectionalLabelingSolver.auditMismatchCount > auditMismatchBefore) {
                status = CGStatus.NUMERICAL_ERROR;
                terminationDetail = "Reduced-cost audit mismatch occurred during pricing";
                System.err.printf("  [CG] pricing audit failed: %d new mismatch(es)%n",
                        BidirectionalLabelingSolver.auditMismatchCount - auditMismatchBefore);
                break;
            }

            // === Step 5: Add only genuinely new negative reduced cost columns ===
            PricingInsertion exactInsertion = insertPricingRoutes(lastPricingResult);
            int insertedColumns = exactInsertion.inserted();
            int duplicateColumns = exactInsertion.duplicates();
            pricingAggregate.recordColumns(insertedColumns, duplicateColumns);

            System.out.printf("  CG Iter %d: phase=%s RMP=%.4f, pass=%s strategy=%s "
                            + "pricing=%s exhaustive=%b "
                            + "routes=%d inserted=%d duplicates=%d (columns=%d, model=%d/%d)%n",
                    iterationCount, phaseOneIteration ? "I" : "II", rmpValue,
                    lastPricingResult.getPricingPass(),
                    lastPricingResult.getStats().getPricingStrategy(),
                    lastPricingResult.getTermination(),
                    lastPricingResult.isExhaustive(), lastPricingResult.getRoutes().size(),
                    insertedColumns, duplicateColumns, columns.size(),
                    master.getModelVersion(), master.getSolvedVersion());

            if (insertedColumns > 0) {
                lastPricingResult = null;
                lastHeuristicPricingResult = null;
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
                if (master.isPhaseOneActive()) {
                    double phaseOneLowerBound = master.getPhaseOneObjective()
                            - instance.getNumVehicles()
                            * BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE;
                    if (canCertifyPricing()
                            && isCurrentExactPricingCertificate(
                                    lastPricingResult, master.getSolvedVersion())
                            && phaseOneLowerBound > ARTIFICIAL_TOL) {
                        status = CGStatus.RMP_INFEASIBLE;
                        infeasibilityProof = InfeasibilityProof.EXHAUSTIVE_PHASE_ONE;
                        terminationDetail = String.format(Locale.ROOT,
                                "Exhaustive Phase-I pricing proved artificial lower bound %.9g",
                                phaseOneLowerBound);
                    } else {
                        String blocker = pricingCertificationBlocker();
                        status = CGStatus.PRICING_LIMITED;
                        terminationDetail = String.format(Locale.ROOT,
                                "Phase-I residual is not proof-safe after pricing tolerance "
                                        + "(objective=%.9g lowerBound=%.9g certified=%b "
                                        + "blocker=%s)",
                                master.getPhaseOneObjective(), phaseOneLowerBound,
                                blocker == null, blocker == null ? "NONE" : blocker);
                    }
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
                status = CGStatus.NUMERICAL_ERROR;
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
        int positiveBranchArtificialRows = master.isSolutionCurrent()
                ? master.getPositiveBranchArtificialCount() : 0;
        double positiveBranchArtificialMass = master.isSolutionCurrent()
                ? master.getPositiveBranchArtificialMass() : 0.0;
        warnIfRobustArtificialsRemain(
                positiveRobustArtificialRows, positiveRobustArtificialMass);
        warnIfBranchArtificialsRemain(
                positiveBranchArtificialRows, positiveBranchArtificialMass);
        boolean lowerBoundProven = canCertifyPricing()
                && status == CGStatus.PRICING_COMPLETE
                && isCurrentExactPricingCertificate(lastPricingResult, solvedVersion)
                && modelVersion == solvedVersion
                && positiveArtificialMass <= ARTIFICIAL_TOL
                && positiveRobustArtificialMass <= ARTIFICIAL_TOL
                && positiveBranchArtificialMass <= ARTIFICIAL_TOL;
        double lowerBoundValue = Double.NaN;
        if (lowerBoundProven) {
            lowerBoundValue = objective - instance.getNumVehicles()
                    * BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE;
            status = CGStatus.LP_OPTIMAL;
            terminationDetail = "Certified elementary pricing completed within reduced-cost tolerance";
        } else if (status == CGStatus.PRICING_COMPLETE && !canCertifyPricing()) {
            terminationDetail = "Pricing completed but exact lower-bound certification is blocked: "
                    + pricingCertificationBlocker();
        }

        int numConstraints = master.getNumConstraints();
        List<SubsetRowCut> activeCuts = new ArrayList<>(master.getActiveCuts());
        List<CutManager.RobustRow> activeRobustRows =
                new ArrayList<>(master.getActiveRobustRows());
        List<BranchingRule> activeBranchingRules =
                new ArrayList<>(master.getBranchingRules());
        master.dispose();

        PricingAggregate pricingSnapshot = pricingAggregate.snapshot(
                ngManager != null, allowNewCutSeparation,
                activeCuts.size(), activeRobustRows.size());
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
                lastHeuristicPricingResult,
                modelVersion,
                solvedVersion,
                positiveArtificialColumns,
                positiveArtificialMass,
                positiveRobustArtificialRows,
                positiveRobustArtificialMass,
                positiveBranchArtificialRows,
                positiveBranchArtificialMass,
                infeasibilityProof,
                lowerBoundProven,
                lowerBoundValue,
                numConstraints,
                activeCuts,
                activeRobustRows,
                activeBranchingRules,
                pricingSnapshot
        );
    }

    private PricingInsertion insertPricingRoutes(
            BidirectionalLabelingSolver.PricingResult result) {
        int inserted = 0;
        int duplicates = 0;
        if (result == null) return new PricingInsertion(0, 0);
        for (BidirectionalLabelingSolver.PricingRoute route : result.getRoutes()) {
            if (route.reducedCost
                    >= -BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE) continue;
            Column col = new Column(nextColumnId, route.nodes, route.cost,
                    route.reducedCost, instance);
            if (addExistingColumn(col)) inserted++;
            else duplicates++;
        }
        return new PricingInsertion(inserted, duplicates);
    }

    private static boolean isCurrentExactPricingCertificate(
            BidirectionalLabelingSolver.PricingResult result, long solvedVersion) {
        return result != null
                && result.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.EXACT_UNRESTRICTED
                && result.isExhaustive()
                && result.getPricingContextVersion() == solvedVersion;
    }

    private record PricingInsertion(int inserted, int duplicates) {}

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

    private boolean canCertifyPricing() {
        return pricingCertificationBlocker() == null;
    }

    private String pricingCertificationBlocker() {
        if (!PRICING_CORRECTNESS_CERTIFIED) {
            return "pricing correctness contract is not certified";
        }
        if (ngManager != null) {
            return "NG-route relaxation is active";
        }
        for (CutManager.RobustRow row : master.getActiveRobustRows()) {
            if (!row.supportsExactPricingCertificate()) {
                return String.format(Locale.ROOT,
                        "robust row id=%d family=%s pricingDual=%s validity=%s",
                        row.getRowId(), row.getFamily(), row.getPricingDualCapability(),
                        row.getValidityCertification());
            }
        }
        for (BranchingRule rule : branchingRules) {
            if (!rule.supportsPricingDual()) {
                return "branching rule lacks an additive pricing dual: " + rule;
            }
        }
        return null;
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

    private static void warnIfBranchArtificialsRemain(int count, double mass) {
        if (count > 0) {
            System.out.printf("[WARN] CG incomplete: %d positive branch-row Phase-I variables "
                    + "(mass=%.9g) remain%n", count, mass);
        }
    }

    public List<Column> getColumns() { return columns; }
    public MasterProblem getMaster() { return master; }

    /** Immutable pricing/cut counters for one CG solve or an aggregate of solves. */
    public static final class PricingAggregate {
        private final long pricingCalls;
        private final long phaseOneCalls;
        private final long phaseTwoCalls;
        private final long exhaustiveCalls;
        private final long limitedCalls;
        private final Map<BidirectionalLabelingSolver.PricingTermination, Integer>
                primaryTerminationCounts;
        private final Map<BidirectionalLabelingSolver.PricingTermination, Integer>
                triggeredLimitCounts;
        private final long heuristicPricingCalls;
        private final long heuristicExhaustiveCalls;
        private final long heuristicLimitedCalls;
        private final Map<BidirectionalLabelingSolver.PricingTermination, Integer>
                heuristicPrimaryTerminationCounts;
        private final Map<BidirectionalLabelingSolver.PricingTermination, Integer>
                heuristicTriggeredLimitCounts;
        private final long forwardLabelsCreated;
        private final long backwardLabelsCreated;
        private final long forwardLabelsProcessed;
        private final long backwardLabelsProcessed;
        private final long forwardLabelsDominated;
        private final long backwardLabelsDominated;
        private final long forwardLabelsAccepted;
        private final long backwardLabelsAccepted;
        private final long forwardLabelsRejected;
        private final long backwardLabelsRejected;
        private final long forwardLabelsRetired;
        private final long backwardLabelsRetired;
        private final long forwardInactiveSkipped;
        private final long backwardInactiveSkipped;
        private final long mergePairsChecked;
        private final long forwardTimeMs;
        private final long backwardTimeMs;
        private final long mergeTimeMs;
        private final long negativeRoutesFound;
        private final long routesReturned;
        private final long generatedColumns;
        private final long duplicateColumns;
        private final long heuristicForwardLabelsCreated;
        private final long heuristicBackwardLabelsCreated;
        private final long heuristicForwardLabelsProcessed;
        private final long heuristicBackwardLabelsProcessed;
        private final long heuristicForwardLabelsDominated;
        private final long heuristicBackwardLabelsDominated;
        private final long heuristicMergePairsChecked;
        private final long heuristicForwardTimeMs;
        private final long heuristicBackwardTimeMs;
        private final long heuristicMergeTimeMs;
        private final long heuristicNegativeRoutesFound;
        private final long heuristicRoutesReturned;
        private final long heuristicGeneratedColumns;
        private final long heuristicDuplicateColumns;
        private final long heuristicForwardCandidateArcs;
        private final long heuristicForwardRetainedArcs;
        private final long heuristicBackwardCandidateArcs;
        private final long heuristicBackwardRetainedArcs;
        private final long heuristicForwardMaskRejected;
        private final long heuristicBackwardMaskRejected;
        private final String heuristicForwardDominanceMode;
        private final String heuristicBackwardDominanceMode;
        private final String heuristicSrDominanceMode;
        private final long srRowsAdded;
        private final long rciRowsAdded;
        private final long twoPathRowsAdded;
        private final String pricingStrategy;
        private final String forwardDominanceMode;
        private final String backwardDominanceMode;
        private final String srDominanceMode;
        private final boolean ngEffective;
        private final boolean cutsEnabled;
        private final int activeSrRows;
        private final int activeRobustRows;

        private PricingAggregate(MutablePricingAggregate source,
                                 boolean ngEffective, boolean cutsEnabled,
                                 int activeSrRows, int activeRobustRows) {
            this.pricingCalls = source.pricingCalls;
            this.phaseOneCalls = source.phaseOneCalls;
            this.phaseTwoCalls = source.phaseTwoCalls;
            this.exhaustiveCalls = source.exhaustiveCalls;
            this.limitedCalls = source.limitedCalls;
            this.primaryTerminationCounts = Collections.unmodifiableMap(
                    new EnumMap<>(source.primaryTerminationCounts));
            this.triggeredLimitCounts = Collections.unmodifiableMap(
                    new EnumMap<>(source.triggeredLimitCounts));
            this.heuristicPricingCalls = source.heuristicPricingCalls;
            this.heuristicExhaustiveCalls = source.heuristicExhaustiveCalls;
            this.heuristicLimitedCalls = source.heuristicLimitedCalls;
            this.heuristicPrimaryTerminationCounts = Collections.unmodifiableMap(
                    new EnumMap<>(source.heuristicPrimaryTerminationCounts));
            this.heuristicTriggeredLimitCounts = Collections.unmodifiableMap(
                    new EnumMap<>(source.heuristicTriggeredLimitCounts));
            this.forwardLabelsCreated = source.forwardLabelsCreated;
            this.backwardLabelsCreated = source.backwardLabelsCreated;
            this.forwardLabelsProcessed = source.forwardLabelsProcessed;
            this.backwardLabelsProcessed = source.backwardLabelsProcessed;
            this.forwardLabelsDominated = source.forwardLabelsDominated;
            this.backwardLabelsDominated = source.backwardLabelsDominated;
            this.forwardLabelsAccepted = source.forwardLabelsAccepted;
            this.backwardLabelsAccepted = source.backwardLabelsAccepted;
            this.forwardLabelsRejected = source.forwardLabelsRejected;
            this.backwardLabelsRejected = source.backwardLabelsRejected;
            this.forwardLabelsRetired = source.forwardLabelsRetired;
            this.backwardLabelsRetired = source.backwardLabelsRetired;
            this.forwardInactiveSkipped = source.forwardInactiveSkipped;
            this.backwardInactiveSkipped = source.backwardInactiveSkipped;
            this.mergePairsChecked = source.mergePairsChecked;
            this.forwardTimeMs = source.forwardTimeMs;
            this.backwardTimeMs = source.backwardTimeMs;
            this.mergeTimeMs = source.mergeTimeMs;
            this.negativeRoutesFound = source.negativeRoutesFound;
            this.routesReturned = source.routesReturned;
            this.generatedColumns = source.generatedColumns;
            this.duplicateColumns = source.duplicateColumns;
            this.heuristicForwardLabelsCreated = source.heuristicForwardLabelsCreated;
            this.heuristicBackwardLabelsCreated = source.heuristicBackwardLabelsCreated;
            this.heuristicForwardLabelsProcessed = source.heuristicForwardLabelsProcessed;
            this.heuristicBackwardLabelsProcessed = source.heuristicBackwardLabelsProcessed;
            this.heuristicForwardLabelsDominated = source.heuristicForwardLabelsDominated;
            this.heuristicBackwardLabelsDominated = source.heuristicBackwardLabelsDominated;
            this.heuristicMergePairsChecked = source.heuristicMergePairsChecked;
            this.heuristicForwardTimeMs = source.heuristicForwardTimeMs;
            this.heuristicBackwardTimeMs = source.heuristicBackwardTimeMs;
            this.heuristicMergeTimeMs = source.heuristicMergeTimeMs;
            this.heuristicNegativeRoutesFound = source.heuristicNegativeRoutesFound;
            this.heuristicRoutesReturned = source.heuristicRoutesReturned;
            this.heuristicGeneratedColumns = source.heuristicGeneratedColumns;
            this.heuristicDuplicateColumns = source.heuristicDuplicateColumns;
            this.heuristicForwardCandidateArcs = source.heuristicForwardCandidateArcs;
            this.heuristicForwardRetainedArcs = source.heuristicForwardRetainedArcs;
            this.heuristicBackwardCandidateArcs = source.heuristicBackwardCandidateArcs;
            this.heuristicBackwardRetainedArcs = source.heuristicBackwardRetainedArcs;
            this.heuristicForwardMaskRejected = source.heuristicForwardMaskRejected;
            this.heuristicBackwardMaskRejected = source.heuristicBackwardMaskRejected;
            this.heuristicForwardDominanceMode = source.heuristicForwardDominanceMode;
            this.heuristicBackwardDominanceMode = source.heuristicBackwardDominanceMode;
            this.heuristicSrDominanceMode = source.heuristicSrDominanceMode;
            this.srRowsAdded = source.srRowsAdded;
            this.rciRowsAdded = source.rciRowsAdded;
            this.twoPathRowsAdded = source.twoPathRowsAdded;
            this.pricingStrategy = source.pricingStrategy;
            this.forwardDominanceMode = source.forwardDominanceMode;
            this.backwardDominanceMode = source.backwardDominanceMode;
            this.srDominanceMode = source.srDominanceMode;
            this.ngEffective = ngEffective;
            this.cutsEnabled = cutsEnabled;
            this.activeSrRows = Math.max(0, activeSrRows);
            this.activeRobustRows = Math.max(0, activeRobustRows);
        }

        public static PricingAggregate empty() {
            return new MutablePricingAggregate().snapshot(false, false, 0, 0);
        }

        public PricingAggregate plus(PricingAggregate other) {
            if (other == null) return this;
            MutablePricingAggregate total = new MutablePricingAggregate();
            total.add(this);
            total.add(other);
            return total.snapshot(ngEffective || other.ngEffective,
                    cutsEnabled || other.cutsEnabled,
                    Math.max(activeSrRows, other.activeSrRows),
                    Math.max(activeRobustRows, other.activeRobustRows));
        }

        public long getPricingCalls() { return pricingCalls; }
        public long getPhaseOneCalls() { return phaseOneCalls; }
        public long getPhaseTwoCalls() { return phaseTwoCalls; }
        public long getExhaustiveCalls() { return exhaustiveCalls; }
        public long getLimitedCalls() { return limitedCalls; }
        public Map<BidirectionalLabelingSolver.PricingTermination, Integer>
                getPrimaryTerminationCounts() { return primaryTerminationCounts; }
        public Map<BidirectionalLabelingSolver.PricingTermination, Integer>
                getTriggeredLimitCounts() { return triggeredLimitCounts; }
        public long getHeuristicPricingCalls() { return heuristicPricingCalls; }
        public long getHeuristicExhaustiveCalls() { return heuristicExhaustiveCalls; }
        public long getHeuristicLimitedCalls() { return heuristicLimitedCalls; }
        public Map<BidirectionalLabelingSolver.PricingTermination, Integer>
                getHeuristicPrimaryTerminationCounts() {
            return heuristicPrimaryTerminationCounts;
        }
        public Map<BidirectionalLabelingSolver.PricingTermination, Integer>
                getHeuristicTriggeredLimitCounts() {
            return heuristicTriggeredLimitCounts;
        }
        public long getForwardLabelsCreated() { return forwardLabelsCreated; }
        public long getBackwardLabelsCreated() { return backwardLabelsCreated; }
        public long getLabelsCreated() { return forwardLabelsCreated + backwardLabelsCreated; }
        public long getForwardLabelsProcessed() { return forwardLabelsProcessed; }
        public long getBackwardLabelsProcessed() { return backwardLabelsProcessed; }
        public long getLabelsProcessed() { return forwardLabelsProcessed + backwardLabelsProcessed; }
        public long getForwardLabelsDominated() { return forwardLabelsDominated; }
        public long getBackwardLabelsDominated() { return backwardLabelsDominated; }
        public long getLabelsDominated() { return forwardLabelsDominated + backwardLabelsDominated; }
        public long getForwardLabelsAccepted() { return forwardLabelsAccepted; }
        public long getBackwardLabelsAccepted() { return backwardLabelsAccepted; }
        public long getLabelsAccepted() { return forwardLabelsAccepted + backwardLabelsAccepted; }
        public long getForwardLabelsRejected() { return forwardLabelsRejected; }
        public long getBackwardLabelsRejected() { return backwardLabelsRejected; }
        public long getLabelsRejected() { return forwardLabelsRejected + backwardLabelsRejected; }
        public long getForwardLabelsRetired() { return forwardLabelsRetired; }
        public long getBackwardLabelsRetired() { return backwardLabelsRetired; }
        public long getLabelsRetired() { return forwardLabelsRetired + backwardLabelsRetired; }
        public long getForwardInactiveLabelsSkipped() { return forwardInactiveSkipped; }
        public long getBackwardInactiveLabelsSkipped() { return backwardInactiveSkipped; }
        public long getInactiveLabelsSkipped() {
            return forwardInactiveSkipped + backwardInactiveSkipped;
        }
        public long getMergePairsChecked() { return mergePairsChecked; }
        public long getForwardTimeMs() { return forwardTimeMs; }
        public long getBackwardTimeMs() { return backwardTimeMs; }
        public long getMergeTimeMs() { return mergeTimeMs; }
        public long getPricingTimeMs() { return forwardTimeMs + backwardTimeMs + mergeTimeMs; }
        public long getNegativeRoutesFound() { return negativeRoutesFound; }
        public long getRoutesReturned() { return routesReturned; }
        public long getGeneratedColumns() { return generatedColumns; }
        public long getDuplicateColumns() { return duplicateColumns; }
        public long getHeuristicForwardLabelsCreated() {
            return heuristicForwardLabelsCreated;
        }
        public long getHeuristicBackwardLabelsCreated() {
            return heuristicBackwardLabelsCreated;
        }
        public long getHeuristicLabelsCreated() {
            return heuristicForwardLabelsCreated + heuristicBackwardLabelsCreated;
        }
        public long getHeuristicForwardLabelsProcessed() {
            return heuristicForwardLabelsProcessed;
        }
        public long getHeuristicBackwardLabelsProcessed() {
            return heuristicBackwardLabelsProcessed;
        }
        public long getHeuristicLabelsProcessed() {
            return heuristicForwardLabelsProcessed + heuristicBackwardLabelsProcessed;
        }
        public long getHeuristicForwardLabelsDominated() {
            return heuristicForwardLabelsDominated;
        }
        public long getHeuristicBackwardLabelsDominated() {
            return heuristicBackwardLabelsDominated;
        }
        public long getHeuristicLabelsDominated() {
            return heuristicForwardLabelsDominated + heuristicBackwardLabelsDominated;
        }
        public long getHeuristicMergePairsChecked() { return heuristicMergePairsChecked; }
        public long getHeuristicForwardTimeMs() { return heuristicForwardTimeMs; }
        public long getHeuristicBackwardTimeMs() { return heuristicBackwardTimeMs; }
        public long getHeuristicMergeTimeMs() { return heuristicMergeTimeMs; }
        public long getHeuristicPricingTimeMs() {
            return heuristicForwardTimeMs + heuristicBackwardTimeMs + heuristicMergeTimeMs;
        }
        public long getHeuristicNegativeRoutesFound() {
            return heuristicNegativeRoutesFound;
        }
        public long getHeuristicRoutesReturned() { return heuristicRoutesReturned; }
        public long getHeuristicGeneratedColumns() { return heuristicGeneratedColumns; }
        public long getHeuristicDuplicateColumns() { return heuristicDuplicateColumns; }
        public long getTotalGeneratedColumns() {
            return generatedColumns + heuristicGeneratedColumns;
        }
        public long getTotalDuplicateColumns() {
            return duplicateColumns + heuristicDuplicateColumns;
        }
        public long getHeuristicForwardCandidateArcs() {
            return heuristicForwardCandidateArcs;
        }
        public long getHeuristicForwardRetainedArcs() {
            return heuristicForwardRetainedArcs;
        }
        public long getHeuristicBackwardCandidateArcs() {
            return heuristicBackwardCandidateArcs;
        }
        public long getHeuristicBackwardRetainedArcs() {
            return heuristicBackwardRetainedArcs;
        }
        public long getHeuristicForwardMaskRejected() {
            return heuristicForwardMaskRejected;
        }
        public long getHeuristicBackwardMaskRejected() {
            return heuristicBackwardMaskRejected;
        }
        public long getHeuristicMaskRejected() {
            return heuristicForwardMaskRejected + heuristicBackwardMaskRejected;
        }
        public String getHeuristicForwardDominanceMode() {
            return heuristicForwardDominanceMode;
        }
        public String getHeuristicBackwardDominanceMode() {
            return heuristicBackwardDominanceMode;
        }
        public String getHeuristicSrDominanceMode() { return heuristicSrDominanceMode; }
        public long getSrRowsAdded() { return srRowsAdded; }
        public long getRciRowsAdded() { return rciRowsAdded; }
        public long getTwoPathRowsAdded() { return twoPathRowsAdded; }
        public String getPricingStrategy() { return pricingStrategy; }
        public String getForwardDominanceMode() { return forwardDominanceMode; }
        public String getBackwardDominanceMode() { return backwardDominanceMode; }
        public String getSrDominanceMode() { return srDominanceMode; }
        public boolean isNgEffective() { return ngEffective; }
        public boolean isCutsEnabled() { return cutsEnabled; }
        public int getActiveSrRows() { return activeSrRows; }
        public int getActiveRobustRows() { return activeRobustRows; }
    }

    private static final class MutablePricingAggregate {
        long pricingCalls;
        long phaseOneCalls;
        long phaseTwoCalls;
        long exhaustiveCalls;
        long limitedCalls;
        final EnumMap<BidirectionalLabelingSolver.PricingTermination, Integer>
                primaryTerminationCounts = new EnumMap<>(
                        BidirectionalLabelingSolver.PricingTermination.class);
        final EnumMap<BidirectionalLabelingSolver.PricingTermination, Integer>
                triggeredLimitCounts = new EnumMap<>(
                        BidirectionalLabelingSolver.PricingTermination.class);
        long heuristicPricingCalls;
        long heuristicExhaustiveCalls;
        long heuristicLimitedCalls;
        final EnumMap<BidirectionalLabelingSolver.PricingTermination, Integer>
                heuristicPrimaryTerminationCounts = new EnumMap<>(
                        BidirectionalLabelingSolver.PricingTermination.class);
        final EnumMap<BidirectionalLabelingSolver.PricingTermination, Integer>
                heuristicTriggeredLimitCounts = new EnumMap<>(
                        BidirectionalLabelingSolver.PricingTermination.class);
        long forwardLabelsCreated;
        long backwardLabelsCreated;
        long forwardLabelsProcessed;
        long backwardLabelsProcessed;
        long forwardLabelsDominated;
        long backwardLabelsDominated;
        long forwardLabelsAccepted;
        long backwardLabelsAccepted;
        long forwardLabelsRejected;
        long backwardLabelsRejected;
        long forwardLabelsRetired;
        long backwardLabelsRetired;
        long forwardInactiveSkipped;
        long backwardInactiveSkipped;
        long mergePairsChecked;
        long forwardTimeMs;
        long backwardTimeMs;
        long mergeTimeMs;
        long negativeRoutesFound;
        long routesReturned;
        long generatedColumns;
        long duplicateColumns;
        long heuristicForwardLabelsCreated;
        long heuristicBackwardLabelsCreated;
        long heuristicForwardLabelsProcessed;
        long heuristicBackwardLabelsProcessed;
        long heuristicForwardLabelsDominated;
        long heuristicBackwardLabelsDominated;
        long heuristicMergePairsChecked;
        long heuristicForwardTimeMs;
        long heuristicBackwardTimeMs;
        long heuristicMergeTimeMs;
        long heuristicNegativeRoutesFound;
        long heuristicRoutesReturned;
        long heuristicGeneratedColumns;
        long heuristicDuplicateColumns;
        long heuristicForwardCandidateArcs;
        long heuristicForwardRetainedArcs;
        long heuristicBackwardCandidateArcs;
        long heuristicBackwardRetainedArcs;
        long heuristicForwardMaskRejected;
        long heuristicBackwardMaskRejected;
        String heuristicForwardDominanceMode = "NONE";
        String heuristicBackwardDominanceMode = "NONE";
        String heuristicSrDominanceMode = "NONE";
        long srRowsAdded;
        long rciRowsAdded;
        long twoPathRowsAdded;
        String pricingStrategy = "NONE";
        String forwardDominanceMode = "NONE";
        String backwardDominanceMode = "NONE";
        String srDominanceMode = "NONE";

        void recordPricing(BidirectionalLabelingSolver.PricingResult result,
                           boolean phaseOne) {
            if (result == null) return;
            pricingCalls++;
            if (phaseOne) phaseOneCalls++; else phaseTwoCalls++;
            if (result.isExhaustive()) exhaustiveCalls++; else limitedCalls++;
            increment(primaryTerminationCounts, result.getTermination(), 1);
            for (BidirectionalLabelingSolver.PricingTermination limit
                    : result.getTriggeredLimits()) {
                increment(triggeredLimitCounts, limit, 1);
            }
            BidirectionalLabelingSolver.PricingStats stats = result.getStats();
            forwardLabelsCreated += stats.getForwardLabelsCreated();
            backwardLabelsCreated += stats.getBackwardLabelsCreated();
            forwardLabelsProcessed += stats.getForwardLabelsProcessed();
            backwardLabelsProcessed += stats.getBackwardLabelsProcessed();
            forwardLabelsDominated += stats.getForwardLabelsDominated();
            backwardLabelsDominated += stats.getBackwardLabelsDominated();
            forwardLabelsAccepted += stats.getForwardLabelsAccepted();
            backwardLabelsAccepted += stats.getBackwardLabelsAccepted();
            forwardLabelsRejected += stats.getForwardLabelsRejectedDominated();
            backwardLabelsRejected += stats.getBackwardLabelsRejectedDominated();
            forwardLabelsRetired += stats.getForwardLabelsRetired();
            backwardLabelsRetired += stats.getBackwardLabelsRetired();
            forwardInactiveSkipped += stats.getForwardInactiveLabelsSkipped();
            backwardInactiveSkipped += stats.getBackwardInactiveLabelsSkipped();
            mergePairsChecked += stats.getMergePairsChecked();
            forwardTimeMs += stats.getForwardTimeMs();
            backwardTimeMs += stats.getBackwardTimeMs();
            mergeTimeMs += stats.getMergeTimeMs();
            negativeRoutesFound += stats.getRoutesFound();
            routesReturned += stats.getRoutesReturned();
            pricingStrategy = mergeName(pricingStrategy,
                    stats.getPricingStrategy().name());
            forwardDominanceMode = mergeName(forwardDominanceMode,
                    stats.getForwardDominanceMode().name());
            backwardDominanceMode = mergeName(backwardDominanceMode,
                    stats.getBackwardDominanceMode().name());
            srDominanceMode = mergeName(srDominanceMode,
                    stats.getSrDominanceMode().name());
        }

        void recordColumns(int inserted, int duplicates) {
            generatedColumns += Math.max(0, inserted);
            duplicateColumns += Math.max(0, duplicates);
        }

        void recordHeuristicPricing(BidirectionalLabelingSolver.PricingResult result) {
            if (result == null) return;
            heuristicPricingCalls++;
            if (result.isExhaustive()) heuristicExhaustiveCalls++;
            else heuristicLimitedCalls++;
            increment(heuristicPrimaryTerminationCounts, result.getTermination(), 1);
            for (BidirectionalLabelingSolver.PricingTermination limit
                    : result.getTriggeredLimits()) {
                increment(heuristicTriggeredLimitCounts, limit, 1);
            }
            BidirectionalLabelingSolver.PricingStats stats = result.getStats();
            heuristicForwardLabelsCreated += stats.getForwardLabelsCreated();
            heuristicBackwardLabelsCreated += stats.getBackwardLabelsCreated();
            heuristicForwardLabelsProcessed += stats.getForwardLabelsProcessed();
            heuristicBackwardLabelsProcessed += stats.getBackwardLabelsProcessed();
            heuristicForwardLabelsDominated += stats.getForwardLabelsDominated();
            heuristicBackwardLabelsDominated += stats.getBackwardLabelsDominated();
            heuristicMergePairsChecked += stats.getMergePairsChecked();
            heuristicForwardTimeMs += stats.getForwardTimeMs();
            heuristicBackwardTimeMs += stats.getBackwardTimeMs();
            heuristicMergeTimeMs += stats.getMergeTimeMs();
            heuristicNegativeRoutesFound += stats.getRoutesFound();
            heuristicRoutesReturned += stats.getRoutesReturned();
            heuristicForwardCandidateArcs += stats.getHeuristicForwardCandidateArcs();
            heuristicForwardRetainedArcs += stats.getHeuristicForwardRetainedArcs();
            heuristicBackwardCandidateArcs += stats.getHeuristicBackwardCandidateArcs();
            heuristicBackwardRetainedArcs += stats.getHeuristicBackwardRetainedArcs();
            heuristicForwardMaskRejected += stats.getHeuristicForwardMaskRejected();
            heuristicBackwardMaskRejected += stats.getHeuristicBackwardMaskRejected();
            heuristicForwardDominanceMode = mergeName(
                    heuristicForwardDominanceMode,
                    stats.getForwardDominanceMode().name());
            heuristicBackwardDominanceMode = mergeName(
                    heuristicBackwardDominanceMode,
                    stats.getBackwardDominanceMode().name());
            heuristicSrDominanceMode = mergeName(
                    heuristicSrDominanceMode, stats.getSrDominanceMode().name());
        }

        void recordHeuristicColumns(int inserted, int duplicates) {
            heuristicGeneratedColumns += Math.max(0, inserted);
            heuristicDuplicateColumns += Math.max(0, duplicates);
        }

        void recordSrRows(int count) { srRowsAdded += Math.max(0, count); }
        void recordRciRows(int count) { rciRowsAdded += Math.max(0, count); }
        void recordTwoPathRows(int count) { twoPathRowsAdded += Math.max(0, count); }

        void add(PricingAggregate value) {
            pricingCalls += value.pricingCalls;
            phaseOneCalls += value.phaseOneCalls;
            phaseTwoCalls += value.phaseTwoCalls;
            exhaustiveCalls += value.exhaustiveCalls;
            limitedCalls += value.limitedCalls;
            addMap(primaryTerminationCounts, value.primaryTerminationCounts);
            addMap(triggeredLimitCounts, value.triggeredLimitCounts);
            heuristicPricingCalls += value.heuristicPricingCalls;
            heuristicExhaustiveCalls += value.heuristicExhaustiveCalls;
            heuristicLimitedCalls += value.heuristicLimitedCalls;
            addMap(heuristicPrimaryTerminationCounts,
                    value.heuristicPrimaryTerminationCounts);
            addMap(heuristicTriggeredLimitCounts,
                    value.heuristicTriggeredLimitCounts);
            forwardLabelsCreated += value.forwardLabelsCreated;
            backwardLabelsCreated += value.backwardLabelsCreated;
            forwardLabelsProcessed += value.forwardLabelsProcessed;
            backwardLabelsProcessed += value.backwardLabelsProcessed;
            forwardLabelsDominated += value.forwardLabelsDominated;
            backwardLabelsDominated += value.backwardLabelsDominated;
            forwardLabelsAccepted += value.forwardLabelsAccepted;
            backwardLabelsAccepted += value.backwardLabelsAccepted;
            forwardLabelsRejected += value.forwardLabelsRejected;
            backwardLabelsRejected += value.backwardLabelsRejected;
            forwardLabelsRetired += value.forwardLabelsRetired;
            backwardLabelsRetired += value.backwardLabelsRetired;
            forwardInactiveSkipped += value.forwardInactiveSkipped;
            backwardInactiveSkipped += value.backwardInactiveSkipped;
            mergePairsChecked += value.mergePairsChecked;
            forwardTimeMs += value.forwardTimeMs;
            backwardTimeMs += value.backwardTimeMs;
            mergeTimeMs += value.mergeTimeMs;
            negativeRoutesFound += value.negativeRoutesFound;
            routesReturned += value.routesReturned;
            generatedColumns += value.generatedColumns;
            duplicateColumns += value.duplicateColumns;
            heuristicForwardLabelsCreated += value.heuristicForwardLabelsCreated;
            heuristicBackwardLabelsCreated += value.heuristicBackwardLabelsCreated;
            heuristicForwardLabelsProcessed += value.heuristicForwardLabelsProcessed;
            heuristicBackwardLabelsProcessed += value.heuristicBackwardLabelsProcessed;
            heuristicForwardLabelsDominated += value.heuristicForwardLabelsDominated;
            heuristicBackwardLabelsDominated += value.heuristicBackwardLabelsDominated;
            heuristicMergePairsChecked += value.heuristicMergePairsChecked;
            heuristicForwardTimeMs += value.heuristicForwardTimeMs;
            heuristicBackwardTimeMs += value.heuristicBackwardTimeMs;
            heuristicMergeTimeMs += value.heuristicMergeTimeMs;
            heuristicNegativeRoutesFound += value.heuristicNegativeRoutesFound;
            heuristicRoutesReturned += value.heuristicRoutesReturned;
            heuristicGeneratedColumns += value.heuristicGeneratedColumns;
            heuristicDuplicateColumns += value.heuristicDuplicateColumns;
            heuristicForwardCandidateArcs += value.heuristicForwardCandidateArcs;
            heuristicForwardRetainedArcs += value.heuristicForwardRetainedArcs;
            heuristicBackwardCandidateArcs += value.heuristicBackwardCandidateArcs;
            heuristicBackwardRetainedArcs += value.heuristicBackwardRetainedArcs;
            heuristicForwardMaskRejected += value.heuristicForwardMaskRejected;
            heuristicBackwardMaskRejected += value.heuristicBackwardMaskRejected;
            heuristicForwardDominanceMode = mergeName(
                    heuristicForwardDominanceMode,
                    value.heuristicForwardDominanceMode);
            heuristicBackwardDominanceMode = mergeName(
                    heuristicBackwardDominanceMode,
                    value.heuristicBackwardDominanceMode);
            heuristicSrDominanceMode = mergeName(
                    heuristicSrDominanceMode, value.heuristicSrDominanceMode);
            srRowsAdded += value.srRowsAdded;
            rciRowsAdded += value.rciRowsAdded;
            twoPathRowsAdded += value.twoPathRowsAdded;
            pricingStrategy = mergeName(pricingStrategy, value.pricingStrategy);
            forwardDominanceMode = mergeName(
                    forwardDominanceMode, value.forwardDominanceMode);
            backwardDominanceMode = mergeName(
                    backwardDominanceMode, value.backwardDominanceMode);
            srDominanceMode = mergeName(srDominanceMode, value.srDominanceMode);
        }

        PricingAggregate snapshot(boolean ngEffective, boolean cutsEnabled,
                                  int activeSrRows, int activeRobustRows) {
            return new PricingAggregate(this, ngEffective, cutsEnabled,
                    activeSrRows, activeRobustRows);
        }

        private static String mergeName(String current, String next) {
            if (next == null || "NONE".equals(next)) return current;
            if (current == null || "NONE".equals(current)) return next;
            return current.equals(next) ? current : "MIXED";
        }

        private static void addMap(
                EnumMap<BidirectionalLabelingSolver.PricingTermination, Integer> target,
                Map<BidirectionalLabelingSolver.PricingTermination, Integer> source) {
            for (Map.Entry<BidirectionalLabelingSolver.PricingTermination, Integer> entry
                    : source.entrySet()) {
                increment(target, entry.getKey(), entry.getValue());
            }
        }

        private static void increment(
                EnumMap<BidirectionalLabelingSolver.PricingTermination, Integer> target,
                BidirectionalLabelingSolver.PricingTermination key, int amount) {
            target.merge(key, amount, Integer::sum);
        }
    }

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
        private final BidirectionalLabelingSolver.PricingResult lastHeuristicPricingResult;
        private final long modelVersion;
        private final long solvedVersion;
        private final int positiveArtificialColumns;
        private final double positiveArtificialMass;
        private final int positiveRobustArtificialRows;
        private final double positiveRobustArtificialMass;
        private final int positiveBranchArtificialRows;
        private final double positiveBranchArtificialMass;
        private final InfeasibilityProof infeasibilityProof;
        private final boolean lowerBoundProven;
        private final double lowerBoundValue;
        private final int numConstraints;
        private final List<SubsetRowCut> activeCuts;
        private final List<CutManager.RobustRow> activeRobustRows;
        private final List<BranchingRule> activeBranchingRules;
        private final PricingAggregate pricingAggregate;

        public CGResult(double obj, int iter, double time,
                        List<Column> cols, double[] sol,
                        double[] duals, CutManager cm, int pricingCalls,
                        CGStatus status, String terminationDetail,
                        BidirectionalLabelingSolver.PricingResult lastPricingResult,
                        BidirectionalLabelingSolver.PricingResult lastHeuristicPricingResult,
                        long modelVersion, long solvedVersion,
                        int positiveArtificialColumns, double positiveArtificialMass,
                        int positiveRobustArtificialRows, double positiveRobustArtificialMass,
                        int positiveBranchArtificialRows, double positiveBranchArtificialMass,
                        InfeasibilityProof infeasibilityProof,
                        boolean lowerBoundProven, double lowerBoundValue,
                        int numConstraints, List<SubsetRowCut> activeCuts,
                        List<CutManager.RobustRow> activeRobustRows,
                        List<BranchingRule> activeBranchingRules,
                        PricingAggregate pricingAggregate) {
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
            this.lastHeuristicPricingResult = lastHeuristicPricingResult;
            this.modelVersion = modelVersion;
            this.solvedVersion = solvedVersion;
            this.positiveArtificialColumns = positiveArtificialColumns;
            this.positiveArtificialMass = positiveArtificialMass;
            this.positiveRobustArtificialRows = positiveRobustArtificialRows;
            this.positiveRobustArtificialMass = positiveRobustArtificialMass;
            this.positiveBranchArtificialRows = positiveBranchArtificialRows;
            this.positiveBranchArtificialMass = positiveBranchArtificialMass;
            this.infeasibilityProof = infeasibilityProof == null
                    ? InfeasibilityProof.NONE : infeasibilityProof;
            this.lowerBoundProven = lowerBoundProven;
            this.lowerBoundValue = lowerBoundProven ? lowerBoundValue : Double.NaN;
            this.numConstraints = numConstraints;
            this.activeCuts = Collections.unmodifiableList(new ArrayList<>(activeCuts));
            this.activeRobustRows = Collections.unmodifiableList(
                    new ArrayList<>(activeRobustRows));
            this.activeBranchingRules = Collections.unmodifiableList(
                    new ArrayList<>(activeBranchingRules));
            this.pricingAggregate = pricingAggregate == null
                    ? PricingAggregate.empty() : pricingAggregate;
        }

        public double getObjectiveValue() { return objectiveValue; }
        public int getIterations() { return iterations; }
        public double getSolveTime() { return solveTime; }
        public List<Column> getColumns() { return columns; }
        public double[] getSolution() { return solution != null ? solution.clone() : null; }
        public double[] getDualPrices() { return dualPrices.clone(); }
        public CutManager getCutManager() { return cutManager; }
        public int getPricingCalls() { return pricingCalls; }
        public int getHeuristicPricingCalls() {
            return Math.toIntExact(pricingAggregate.getHeuristicPricingCalls());
        }
        public CGStatus getStatus() { return status; }
        public String getTerminationDetail() { return terminationDetail; }
        public BidirectionalLabelingSolver.PricingResult getLastPricingResult() {
            return lastPricingResult;
        }
        public BidirectionalLabelingSolver.PricingResult getLastHeuristicPricingResult() {
            return lastHeuristicPricingResult;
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
        public int getPositiveBranchArtificialRows() { return positiveBranchArtificialRows; }
        public double getPositiveBranchArtificialMass() { return positiveBranchArtificialMass; }
        public InfeasibilityProof getInfeasibilityProof() { return infeasibilityProof; }
        public boolean isInfeasibilityProven() {
            return infeasibilityProof != InfeasibilityProof.NONE;
        }
        public boolean isLowerBoundProven() { return lowerBoundProven; }
        public double getLowerBoundValue() { return lowerBoundValue; }
        public int getNumConstraints() { return numConstraints; }
        public List<SubsetRowCut> getActiveCuts() { return activeCuts; }
        public List<CutManager.RobustRow> getActiveRobustRows() {
            return activeRobustRows;
        }
        public List<BranchingRule> getActiveBranchingRules() {
            return activeBranchingRules;
        }
        public PricingAggregate getPricingAggregate() { return pricingAggregate; }
        public long getGeneratedColumns() { return pricingAggregate.getGeneratedColumns(); }
        public long getDuplicateColumns() { return pricingAggregate.getDuplicateColumns(); }
        public int getHeuristicGeneratedColumns() {
            return Math.toIntExact(pricingAggregate.getHeuristicGeneratedColumns());
        }
        public int getHeuristicDuplicateColumns() {
            return Math.toIntExact(pricingAggregate.getHeuristicDuplicateColumns());
        }
        public long getTotalGeneratedColumns() {
            return pricingAggregate.getTotalGeneratedColumns();
        }
    }
}
