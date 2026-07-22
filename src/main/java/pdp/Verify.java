package pdp;

import pdp.data.PDPTWInstance;
import pdp.data.Node;
import pdp.labeling.BidirectionalLabelingSolver;
import pdp.solver.PDPTWSolver;
import pdp.solver.Solution;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Verification harness for the PDPTW column-generation implementation.
 *
 * For each instance it:
 *   1. runs the full LP column-generation pipeline (cuts + adaptive NG),
 *   2. checks the reduced-cost audit (merge correctness) found 0 mismatches,
 *   3. accepts an LP lower bound only when CG has an exhaustive pricing
 *      certificate and no positive artificial variables,
 *   4. reports the heuristic integer solution feasibility.
 *
 * Usage: java pdp.Verify [inst1.txt inst2.txt ...]
 *        (defaults to small.txt and PDPTW_instances/LL/lc101.txt)
 */
public class Verify {

    public static void main(String[] args) throws Exception {
        List<String> files = new ArrayList<>();
        if (args.length > 0) {
            for (String a : args) files.add(a);
        } else {
            files.add("small.txt");
            files.add("PDPTW_instances/LL/lc101.txt");
        }

        int passed = 0, failed = 0, limited = 0;
        for (String f : files) {
            if (!new File(f).exists()) {
                System.out.println("[SKIP] not found: " + f);
                continue;
            }
            System.out.println("\n==================================================");
            System.out.println("VERIFY: " + f);
            System.out.println("==================================================");
            String status = verifyOne(f);
            switch (status) {
                case "PASS":    passed++; System.out.println("RESULT: PASS"); break;
                case "LIMITED": limited++; System.out.println(
                        "RESULT: LIMITED (inconclusive; no optimality/lower-bound proof)"); break;
                default:        failed++; System.out.println("RESULT: FAIL"); break;
            }
        }

        System.out.println("\n==================================================");
        System.out.println("SUMMARY: " + passed + " passed, " + limited + " limited, "
                + failed + " failed, " + (passed + limited + failed) + " total");
        System.out.println("==================================================");
        // PASS-only runs exit 0.  LIMITED is deliberately non-zero so automated
        // callers cannot mistake an inconclusive run for a correctness proof.
        int total = passed + limited + failed;
        if (total == 0) {
            System.out.println("[FAIL] no existing input instance was verified");
        }
        System.exit(failed > 0 || total == 0 ? 1 : (limited > 0 ? 2 : 0));
    }

    /**
     * @return "PASS"  – all correctness checks pass and the LP bound is proven,
     *         "LIMITED" – available checks found no contradiction, but pricing
     *                      or CG was incomplete, so correctness/optimality and
     *                      the LP lower bound remain unproven,
     *         "FAIL"  – a genuine correctness defect (audit mismatch, or an
     *                      invalid bound despite all artificials driven out).
     */
    private static String verifyOne(String filePath) throws Exception {
        boolean allOk = true;
        boolean perfLimited = false;

        SolverConfig.applyVerifyDefaults();

        BidirectionalLabelingSolver.auditMismatchCount = 0;

        PDPTWInstance instance = PDPTWInstance.loadFromFile(filePath);
        System.out.println("Instance: " + instance.getName()
                + "  requests=" + instance.getNumRequests()
                + "  vehicles=" + instance.getNumVehicles()
                + "  capacity=" + instance.getVehicleCapacity());

        PDPTWSolver solver = new PDPTWSolver(instance);
        solver.setEnableCuts(true);
        solver.setEnableNGRoutes(true);
        solver.setNgKSize(6);

        Solution solution = solver.solve();
        pdp.colgen.ColumnGenerationSolver.CGResult cg = solver.getLastCGResult();

        double lpBound = cg.getObjectiveValue();
        int iterations = cg.getIterations();
        List<pdp.colgen.Column> allCols = cg.getColumns();
        int realColumns = 0;
        for (pdp.colgen.Column c : allCols) if (!c.isArtificial()) realColumns++;
        int pricingCalls = cg.getPricingCalls();
        int auditMismatch = BidirectionalLabelingSolver.auditMismatchCount;

        pdp.colgen.ColumnGenerationSolver.CGStatus cgStatus = cg.getStatus();
        boolean exactCg = cgStatus == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                && cg.isLowerBoundProven();

        // Detect positive artificial columns at the current RMP solution.
        double[] sol = cg.getSolution();
        int positiveArtificial = cg.getPositiveArtificialColumns();
        double positiveArtificialMass = cg.getPositiveArtificialMass();

        // Trivial feasible upper bound: every request on its own vehicle.
        double trivialUB = 0.0;
        for (int r = 0; r < instance.getNumRequests(); r++) {
            int p = instance.getPickupIndex(r);
            int d = instance.getDeliveryIndex(r);
            int s = instance.getStartDepotIndex();
            int e = instance.getEndDepotIndex();
            trivialUB += instance.getTravelTime(s, p)
                       + instance.getTravelTime(p, d)
                       + instance.getTravelTime(d, e);
        }

        double heurCost = solution.getTotalCost();
        boolean feasible = solution.isFeasible();

        System.out.printf("  CG status: %s%n", cgStatus);
        System.out.printf("  CG termination: %s%n", cg.getTerminationDetail());
        System.out.printf("  Current RMP objective: %.4f%n", lpBound);
        System.out.printf("  RMP model version: %d / solved %d%n",
                cg.getModelVersion(), cg.getSolvedVersion());
        if (cg.getLastPricingResult() != null) {
            BidirectionalLabelingSolver.PricingResult pricing = cg.getLastPricingResult();
            System.out.printf("  Last pricing: %s, exhaustive=%b, limits=%s, bestRC=%s%n",
                    pricing.getTermination(), pricing.isExhaustive(),
                    pricing.getTriggeredLimits(),
                    Double.isFinite(pricing.getBestReducedCost())
                            ? String.format("%.6f", pricing.getBestReducedCost())
                            : "none");
            System.out.printf("  Pricing stats: forward=%d/%d, backward=%d/%d, mergePairs=%d%n",
                    pricing.getStats().getForwardLabelsProcessed(),
                    pricing.getStats().getForwardLabelsCreated(),
                    pricing.getStats().getBackwardLabelsProcessed(),
                    pricing.getStats().getBackwardLabelsCreated(),
                    pricing.getStats().getMergePairsChecked());
        }
        System.out.printf("  CG iterations: %d, pricing calls: %d, real columns: %d (of %d total)%n",
                iterations, pricingCalls, realColumns, allCols.size());
        System.out.printf("  Reduced-cost audit mismatches: %d%n", auditMismatch);
        System.out.printf("  Positive artificial variables: %d (mass=%.9g)%n",
                positiveArtificial, positiveArtificialMass);
        System.out.printf("  Proven LP lower bound: %s%n",
                cg.isLowerBoundProven() ? String.format("%.4f", lpBound) : "unavailable");
        System.out.printf("  Trivial UB (all single-request): %.4f%n", trivialUB);
        System.out.printf("  Heuristic integer cost: %.4f (vehicles=%d)%n",
                heurCost, solution.getNumVehicles());
        System.out.printf("  Heuristic solution feasible: %b%n", feasible);

        // ---- Checks ----
        if (auditMismatch != 0) {
            System.out.println("  [FAIL] reduced-cost audit found mismatches (merge bug)");
            allOk = false;
        } else {
            System.out.println("  [OK]   reduced-cost audit clean");
        }

        switch (cgStatus) {
            case LP_OPTIMAL:
                if (cg.isLowerBoundProven()) {
                    System.out.println("  [OK]   exhaustive pricing certificate available");
                } else {
                    allOk = false;
                    System.out.println("  [FAIL] LP_OPTIMAL status lacks a proven lower-bound certificate");
                }
                break;
            case PRICING_COMPLETE:
                perfLimited = auditMismatch == 0;
                System.out.println("  [LIMITED] pricing search completed, but the implementation is not yet certified exact");
                break;
            case PRICING_LIMITED:
            case ITERATION_LIMIT:
                perfLimited = auditMismatch == 0;
                System.out.println("  [LIMITED] CG did not prove that no negative column remains");
                break;
            case RMP_INFEASIBLE:
            case NUMERICAL_ERROR:
                allOk = false;
                System.out.println("  [FAIL] CG terminated without a valid current relaxation");
                break;
            default:
                allOk = false;
                System.out.println("  [FAIL] unrecognised CG status");
                break;
        }

        if (positiveArtificial > 0) {
            // Artificial columns remaining means the generated column set (bounded
            // by the pricing safeguard) cannot yet cover every request within the
            // vehicle limit.  With a clean audit and CG progress this is a
            // incomplete evidence: the augmented RMP still relies on artificials.
            perfLimited = (auditMismatch == 0);
            System.out.println("  [" + (perfLimited ? "LIMITED" : "FAIL")
                    + "] positive artificial columns remain (RMP not yet feasible for real routes)");
            if (!perfLimited) allOk = false;
        } else {
            System.out.println("  [OK]   all artificial columns driven out (RMP feasible)");
        }

        if (!exactCg) {
            System.out.println("  [LIMITED] current RMP objective is not interpreted as a lower bound");
        } else {
            if (lpBound > trivialUB + 1e-6) {
                System.out.println("  [FAIL] proven LP bound exceeds trivial UB");
                allOk = false;
            } else {
                System.out.println("  [OK]   proven LP bound <= trivial UB");
            }

            if (lpBound > heurCost + 1e-6) {
                System.out.println("  [FAIL] proven LP bound exceeds heuristic integer cost");
                allOk = false;
            } else {
                System.out.println("  [OK]   proven LP bound <= heuristic integer cost");
            }
        }

        if (!feasible && instance.getNumRequests() <= 25) {
            // For small instances the rounding heuristic should produce a feasible
            // solution; for large instances fractional LP may prevent it.
            System.out.println("  [WARN] heuristic solution not feasible (small instance)");
            allOk = false;
        } else if (!feasible) {
            System.out.println("  [WARN] heuristic solution not feasible (large instance - expected for fractional LP)");
        }

        if (realColumns <= instance.getNumRequests() + 1) {
            System.out.println("  [WARN] column generation added no improving routes beyond initial columns");
        } else {
            System.out.println("  [OK]   column generation found improving routes");
        }

        if (!allOk) return "FAIL";
        if (perfLimited) return "LIMITED";
        return "PASS";
    }
}
