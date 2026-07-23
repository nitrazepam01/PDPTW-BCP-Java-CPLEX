package pdp;

import pdp.data.PDPTWInstance;
import pdp.data.Node;
import pdp.data.Request;
import pdp.colgen.Column;
import pdp.colgen.MasterProblem;
import pdp.cuts.CutManager;
import pdp.cuts.SubsetRowCut;
import pdp.branching.BranchNode;
import pdp.branching.BranchAndPrice;
import pdp.branching.BranchingRule;
import pdp.labeling.BidirectionalLabelingSolver;
import pdp.labeling.Label;
import pdp.labeling.NGRouteManager;
import pdp.labeling.ResourceExtensionFunction;
import pdp.solver.PDPTWSolver;
import pdp.solver.RouteChecker;
import pdp.solver.Solution;

import java.io.File;
import java.io.IOException;
import java.util.*;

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
 *        java pdp.Verify --tiny-oracle
 *        java pdp.Verify --tiny-bp
 *        (defaults to small.txt and PDPTW_instances/LL/lc101.txt)
 */
public class Verify {

    private static final double TINY_TOL = 1e-7;
    private static final int TINY_DUAL_CASES_PER_INSTANCE = 12;
    private static final int TINY_ORACLE_INSTANCE_COUNT = 5;
    private static final BidirectionalLabelingSolver.PricingStrategy[] TINY_PRICING_STRATEGIES = {
            BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL,
            BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_STATIC,
            BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_STATIC_SW,
            BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC,
            BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC_SW,
            BidirectionalLabelingSolver.PricingStrategy.FORWARD_ONLY,
            BidirectionalLabelingSolver.PricingStrategy.BACKWARD_ONLY
    };

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--tiny-oracle".equals(args[0])) {
            System.exit(runTinyOracleSuite() == 0 ? 0 : 1);
        }
        if (args.length == 1 && "--tiny-bp".equals(args[0])) {
            System.exit(runTinyBranchAndPriceProbe());
        }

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

    private static int runTinyOracleSuite() {
        System.out.println("==================================================");
        System.out.println("TINY EXACT PRICING ORACLE");
        System.out.println("==================================================");

        Map<String, String> oldProperties = setUnlimitedTinyPricingProperties();
        int failures = 0;
        try {
            failures += checkPaperExactProfileContract();
            failures += checkPaperVehicleFixedCostContract();
            failures += checkRcPlusInstanceContract();
            failures += checkSubsetRowCutContract();
            failures += checkRobustRowContract();
            failures += checkRobustSeparationContract();
            failures += checkBranchingRowContract();
            failures += checkBranchingCgContract();
            failures += checkDominanceCounterexamples();
            failures += checkStaticHalfwayBoundaryCases();
            failures += checkDynamicHalfwayCases();
            failures += checkDynamicHalfwayFinalMergeCertificate();
            failures += checkBackwardDurationDominanceCertificate();
            failures += checkIgnoreOpenPricingAbCertificate();
            failures += checkTwoLevelPricingFallbackCertificate();
            failures += checkTinyInstance(buildWideThreeRequestInstance(), 111);
            failures += checkTinyInstance(buildTightFourRequestInstance(), 15);
            failures += checkTinyInstance(buildDurationTwoRequestInstance(), 1);
            failures += checkTinyInstance(buildBackwardDurationSlackInstance(), 1);
            failures += checkTinyInstance(buildBackwardDurationDominanceInstance(), 3);
            failures += checkReducedCostToleranceCase(buildWideThreeRequestInstance());
            failures += checkCutAwarePricingCertificate(buildWideThreeRequestInstance());
            failures += checkMultiRowCutAwarePricingCertificate(buildTightFourRequestInstance());
            failures += checkTinyColumnGenerationCertification(buildWideThreeRequestInstance());
            failures += checkPaperStatsOutputContract(buildWideThreeRequestInstance());
            failures += checkActiveRowMasterCertificate(buildTightFourRequestInstance());
            failures += checkLexicographicPhaseOneCertificate();
        } finally {
            restoreProperties(oldProperties);
        }

        System.out.println("==================================================");
        int dualCases = TINY_ORACLE_INSTANCE_COUNT * TINY_DUAL_CASES_PER_INSTANCE;
        System.out.printf("TINY ORACLE SUMMARY: %d dual cases x %d strategies "
                        + "(%d pricing runs), %d failure(s)%n",
                dualCases, TINY_PRICING_STRATEGIES.length,
                dualCases * TINY_PRICING_STRATEGIES.length, failures);
        System.out.println("==================================================");
        return failures;
    }

    private static int checkPaperExactProfileContract() {
        String[] keys = {
                "pdp.solver.profile", "pdp.branching.nodeSelection",
                "pdp.pricing.strategy", "pdp.pricing.srDominance",
                "pdp.pricing.timeLimitMs", "pdp.pricing.maxLabels",
                "pdp.pricing.mergeTimeLimitMs", "pdp.pricing.maxMergePairs",
                "pdp.pricing.maxRoutesPerIter", "pdp.cg.maxIterations",
                "pdp.pricing.heuristic.enabled",
                "pdp.pricing.heuristic.maxArcsPerNode",
                "pdp.pricing.heuristic.ignoreOpen",
                "pdp.cuts.twoPath.randomSeed",
                "pdp.cuts.twoPath.trialsPerStart",
                "pdp.cuts.twoPath.noiseMax",
                "pdp.cuts.twoPath.maxStates",
                "pdp.paper.instanceGroup"
        };
        Map<String, String> old = new LinkedHashMap<>();
        for (String key : keys) {
            old.put(key, System.getProperty(key));
            System.clearProperty(key);
        }
        List<String> violations = new ArrayList<>();
        try {
            SolverConfig.applyPaperExactProfile();
            PDPTWInstance instance = buildWideThreeRequestInstance();
            PDPTWSolver solver = new PDPTWSolver(instance);
            BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance);
            BranchAndPrice bap = new BranchAndPrice(
                    instance, null, solver.getMaxBranchNodes(), solver.getTimeLimit());
            String config = SolverConfig.configurationLine(
                    solver.isBranchAndPriceEnabled(), solver.areCutsEnabled(),
                    solver.areRobustCutsEnabled(), solver.areNGRoutesEnabled(), 6,
                    solver.getMaxBranchNodes(), solver.getTimeLimit());
            System.setProperty("pdp.pricing.heuristic.ignoreOpen", "false");
            String arcReducedOnlyConfig = SolverConfig.configurationLine(
                    solver.isBranchAndPriceEnabled(), solver.areCutsEnabled(),
                    solver.areRobustCutsEnabled(), solver.areNGRoutesEnabled(), 6,
                    solver.getMaxBranchNodes(), solver.getTimeLimit());
            String rcConfig = SolverConfig.configurationLine(
                    solver.isBranchAndPriceEnabled(), solver.areCutsEnabled(),
                    solver.areRobustCutsEnabled(), solver.areNGRoutesEnabled(), 6,
                    solver.getMaxBranchNodes(), solver.getTimeLimit(),
                    SolverConfig.PaperInstanceGroup.RC);
            System.setProperty("pdp.pricing.heuristic.ignoreOpen", "true");

            if (!SolverConfig.isPaperExactProfile()
                    || !solver.isBranchAndPriceEnabled()
                    || !solver.areCutsEnabled()
                    || !solver.areRobustCutsEnabled()
                    || solver.areNGRoutesEnabled()) {
                violations.add("BCP, cut-family, or elementary defaults");
            }
            if (pricing.getPricingStrategy()
                    != BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC
                    || pricing.getSrDominanceMode() != Label.SrDominanceMode.TAILORED) {
                violations.add("paper pricing or SR dominance defaults");
            }
            if (bap.getNodeSelectionStrategy()
                    != BranchAndPrice.NodeSelectionStrategy.DEPTH_FIRST) {
                violations.add("depth-first paper tree selection");
            }
            if (!"-1".equals(System.getProperty("pdp.pricing.timeLimitMs"))
                    || !"0".equals(System.getProperty("pdp.pricing.maxLabels"))
                    || !"-1".equals(System.getProperty("pdp.pricing.mergeTimeLimitMs"))
                    || !"0".equals(System.getProperty("pdp.pricing.maxMergePairs"))
                    || !"0".equals(System.getProperty("pdp.pricing.maxRoutesPerIter"))
                    || !"true".equals(System.getProperty(
                            "pdp.pricing.heuristic.enabled"))
                    || !"8".equals(System.getProperty(
                            "pdp.pricing.heuristic.maxArcsPerNode"))
                    || !"true".equals(System.getProperty(
                            "pdp.pricing.heuristic.ignoreOpen"))
                    || !"2009".equals(System.getProperty(
                            "pdp.cuts.twoPath.randomSeed"))
                    || !"5".equals(System.getProperty(
                            "pdp.cuts.twoPath.trialsPerStart"))
                    || !"0.3".equals(System.getProperty(
                            "pdp.cuts.twoPath.noiseMax"))
                    || !"500000".equals(System.getProperty(
                            "pdp.cuts.twoPath.maxStates"))
                    || !Integer.toString(Integer.MAX_VALUE).equals(
                            System.getProperty("pdp.cg.maxIterations"))) {
                violations.add("two-level pricing defaults or exact fallback limits");
            }
            if (!config.contains("profile=PAPER_EXACT_BCP")
                    || !config.contains("branchAndPrice=true")
                    || !config.contains("robustCuts=true")
                    || !config.contains("ngRoutes=false")
                    || !config.contains("pricingPipeline=ARC_REDUCED_THEN_EXACT")
                    || !config.contains("heuristicPricing=true")
                    || !config.contains("heuristicMaxArcsPerNode=8")
                    || !config.contains("heuristicIgnoreOpen=true")
                    || !config.contains("paperArcReduced=true")
                    || !config.contains("paperIgnoreOpen=true")
                    || !config.contains("paperHeuristic=true")
                    || !config.contains("nodeSelection=DEPTH_FIRST")
                    || !config.contains("branchPriority=VEHICLE_THEN_SET_OUTFLOW")
                    || !config.contains("cutOrder=RCI_2PATH_SR")
                    || !config.contains("twoPathRandomSeed=2009")
                    || !config.contains("twoPathTrialsPerStart=5")
                    || !config.contains("twoPathNoiseMax=0.3")
                    || !config.contains("twoPathNoise=IID_UNIFORM_PER_TRIAL_ARC")
                    || !config.contains("twoPathMaxStates=500000")
                    || !config.contains("twoPathFlowStop=3.0")
                    || !config.contains("timeLimitSeconds=3600.00000")) {
                violations.add("structured solver configuration line");
            }
            if (!arcReducedOnlyConfig.contains("heuristicPricing=true")
                    || !arcReducedOnlyConfig.contains("heuristicIgnoreOpen=false")
                    || !arcReducedOnlyConfig.contains("paperArcReduced=true")
                    || !arcReducedOnlyConfig.contains("paperIgnoreOpen=false")
                    || !arcReducedOnlyConfig.contains("paperHeuristic=false")) {
                violations.add("arc-reduced-only configuration audit line");
            }
            if (SolverConfig.PaperInstanceGroup.parse("RC+")
                        != SolverConfig.PaperInstanceGroup.RC_PLUS
                    || !SolverConfig.PaperInstanceGroup.RC.usesVehicleBranchBeforeCuts()
                    || !SolverConfig.PaperInstanceGroup.RC_PLUS_REVERSE
                        .usesVehicleBranchBeforeCuts()
                    || !SolverConfig.PaperInstanceGroup.RC_PLUS.usesRcPlusRelaxation()
                    || !SolverConfig.PaperInstanceGroup.RC_PLUS_REVERSE
                        .usesRcPlusRelaxation()
                    || SolverConfig.PaperInstanceGroup.RC.usesRcPlusRelaxation()
                    || !SolverConfig.PaperInstanceGroup.RC_REVERSE.usesReversedInput()
                    || SolverConfig.PaperInstanceGroup.RC.usesReversedInput()
                    || SolverConfig.PaperInstanceGroup.LL.usesVehicleBranchBeforeCuts()
                    || !rcConfig.contains("paperGroup=RC")
                    || !rcConfig.contains("vehicleBranchBeforeCuts=true")
                    || !rcConfig.contains("rcPlusDerived=false")
                    || !rcConfig.contains("reverseInput=false")) {
                violations.add("paper instance-group configuration");
            }
        } finally {
            restoreProperties(old);
        }

        if (violations.isEmpty()) {
            System.out.println("[OK] paper exact profile: elementary BCP, SR+robust, "
                    + "arc-reduced/ignore-open/exact pricing, depth-first tree and structured config");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] paper exact profile: " + violation);
        }
        return violations.size();
    }

    private static int checkPaperVehicleFixedCostContract() {
        List<String> violations = new ArrayList<>();
        if (SolverConfig.inferPaperInstanceGroup(
                    "PDPTW_instances/RC/AA30_12.ll")
                    != SolverConfig.PaperInstanceGroup.RC
                || SolverConfig.inferPaperInstanceGroup(
                    "PDPTW_instances/RC/probe18.ll")
                    != SolverConfig.PaperInstanceGroup.UNSPECIFIED
                || SolverConfig.inferPaperInstanceGroup(
                    "PDPTW_instances/RC/t_AA30_12.ll")
                    != SolverConfig.PaperInstanceGroup.UNSPECIFIED) {
            violations.add("strict RC filename inference");
        }

        PDPTWInstance instance = buildWideThreeRequestInstance()
                .withVehicleFixedCost(SolverConfig.RC_VEHICLE_FIXED_COST);
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        double[] requestDuals = {4_000.0, 4_000.0, 4_000.0};
        double expected = oracle.enumerateAllRoutes().stream()
                .mapToDouble(route -> route.reducedCost(requestDuals, 0.0))
                .min().orElse(Double.POSITIVE_INFINITY);
        BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance);
        pricing.setPricingStrategy(
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC);
        pricing.setDualPrices(requestDuals, 0.0);
        int auditBefore = BidirectionalLabelingSolver.auditMismatchCount;
        BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
        if (!result.isExhaustive()
                || BidirectionalLabelingSolver.auditMismatchCount != auditBefore
                || Math.abs(result.getBestReducedCost() - expected) > TINY_TOL
                || result.getRoutes().stream().anyMatch(route ->
                    route.cost < SolverConfig.RC_VEHICLE_FIXED_COST - TINY_TOL)) {
            violations.add("fixed vehicle cost in exact pricing and RC audit");
        }

        String config = SolverConfig.configurationLine(true, true, true, false, 6,
                10, 30.0, SolverConfig.PaperInstanceGroup.RC,
                instance.getVehicleFixedCost());
        if (!config.contains("paperGroup=RC")
                || !config.contains("vehicleFixedCost=10000.0000")
                || !config.contains("vehicleBranchBeforeCuts=true")) {
            violations.add("vehicle fixed cost in structured configuration");
        }

        if (violations.isEmpty()) {
            System.out.println("[OK] RC vehicle fixed cost: strict group inference, "
                    + "exact pricing and config audit");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] RC vehicle fixed cost: " + violation);
        }
        return violations.size();
    }

    private static int checkRcPlusInstanceContract() {
        List<String> violations = new ArrayList<>();
        PDPTWInstance source = buildWideThreeRequestInstance()
                .withVehicleFixedCost(SolverConfig.RC_VEHICLE_FIXED_COST);
        double sourceCapacity = source.getVehicleCapacity();
        double sourceMaxDuration = source.getMaxRouteDuration();
        double[] sourceDueTimes = source.getAllNodes().stream()
                .mapToDouble(Node::getDueTime).toArray();
        PDPTWInstance derived = source.withRcPlusData();

        if (derived == source || !derived.isRcPlusDerived()
                || derived.withRcPlusData() != derived) {
            violations.add("immutable and idempotent derivation");
        }
        if (Math.abs(derived.getVehicleCapacity() - source.getVehicleCapacity()
                    - PDPTWInstance.RC_PLUS_CAPACITY_EXTENSION) > TINY_TOL
                || derived.getNumVehicles() != source.getNumVehicles()
                || Math.abs(derived.getVehicleFixedCost() - source.getVehicleFixedCost())
                    > TINY_TOL
                || Math.abs(derived.getMaxRouteDuration() - source.getMaxRouteDuration())
                    > TINY_TOL) {
            violations.add("capacity, horizon, vehicle-count, or fixed-cost preservation");
        }

        for (int i = 0; i < source.getNumNodes(); i++) {
            Node before = source.getNode(i);
            Node after = derived.getNode(i);
            if (before == after
                    || before.getId() != after.getId()
                    || before.getRequestId() != after.getRequestId()
                    || before.getType() != after.getType()
                    || Math.abs(before.getX() - after.getX()) > TINY_TOL
                    || Math.abs(before.getY() - after.getY()) > TINY_TOL
                    || Math.abs(before.getReadyTime() - after.getReadyTime()) > TINY_TOL
                    || Math.abs(before.getDueTime()
                        + PDPTWInstance.RC_PLUS_DUE_EXTENSION
                        - after.getDueTime()) > TINY_TOL
                    || Math.abs(before.getServiceTime() - after.getServiceTime()) > TINY_TOL
                    || Math.abs(before.getLoad() - after.getLoad()) > TINY_TOL) {
                violations.add("node-copy contract at index " + i);
                break;
            }
        }
        for (int i = 0; i < source.getNumRequests(); i++) {
            Request before = source.getRequests().get(i);
            Request after = derived.getRequests().get(i);
            if (before == after
                    || before.getId() != after.getId()
                    || Math.abs(before.getLoad() - after.getLoad()) > TINY_TOL
                    || after.getPickup() != derived.getNode(derived.getPickupIndex(i))
                    || after.getDelivery() != derived.getNode(derived.getDeliveryIndex(i))) {
                violations.add("request-copy and node-pairing contract at request " + i);
                break;
            }
        }
        travelContract:
        for (int i = 0; i < source.getNumNodes(); i++) {
            for (int j = 0; j < source.getNumNodes(); j++) {
                if (Math.abs(source.getTravelTime(i, j) - derived.getTravelTime(i, j))
                            > TINY_TOL
                        || source.isFeasibleArc(i, j) && !derived.isFeasibleArc(i, j)) {
                    violations.add("travel preservation or feasible-arc monotonicity");
                    break travelContract;
                }
            }
        }
        if (source.isRcPlusDerived()
                || Math.abs(source.getVehicleCapacity() - sourceCapacity) > TINY_TOL
                || Math.abs(source.getMaxRouteDuration() - sourceMaxDuration) > TINY_TOL
                || source.getNumNodes() != sourceDueTimes.length) {
            violations.add("source instance remains unchanged");
        } else {
            for (int i = 0; i < sourceDueTimes.length; i++) {
                if (Math.abs(source.getNode(i).getDueTime() - sourceDueTimes[i]) > TINY_TOL) {
                    violations.add("source node remains unchanged at index " + i);
                    break;
                }
            }
        }

        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 100, 0, 0);
        Node end = new Node(3, -1, Node.NodeType.DEPOT,
                0, 0, 0, 100, 0, 0);
        Request request = tinyRequest(0, 1, 2,
                30, 0, 40, 0, 0, 20, 0, 100, 1);
        PDPTWInstance arcSource = new PDPTWInstance(
                "rc-plus-arc", start, end, List.of(request), 2.0, 40.0, 1);
        PDPTWInstance arcDerived = arcSource.withRcPlusData();
        if (arcSource.isFeasibleArc(0, 1) || !arcDerived.isFeasibleArc(0, 1)
                || Math.abs(arcDerived.getMaxRouteDuration() - 40.0) > TINY_TOL) {
            violations.add("feasible-arc rebuild or independent duration preservation");
        }
        PDPTWInstance equalDurationSource = new PDPTWInstance(
                "rc-plus-independent-equal-horizon", start, end, List.of(request),
                2.0, 100.0, 1);
        if (Math.abs(equalDurationSource.withRcPlusData().getMaxRouteDuration() - 100.0)
                > TINY_TOL) {
            violations.add("independent duration provenance when value equals depot horizon");
        }

        try {
            PDPTWInstance loaded = PDPTWInstance.loadFromFile(
                    new File("PDPTW_instances/RC/AA30_12.ll").getPath());
            PDPTWInstance loadedDerived = loaded.withRcPlusData();
            if (Math.abs(loadedDerived.getMaxRouteDuration()
                    - loaded.getMaxRouteDuration()
                    - PDPTWInstance.RC_PLUS_DUE_EXTENSION) > TINY_TOL) {
                violations.add("file-loaded depot-horizon duration extension");
            }
        } catch (IOException e) {
            violations.add("file-loaded duration fixture: " + e.getMessage());
        }

        PDPTWInstance fixedThenRc = buildWideThreeRequestInstance()
                .withVehicleFixedCost(123.0).withRcPlusData();
        PDPTWInstance rcThenFixed = buildWideThreeRequestInstance()
                .withRcPlusData().withVehicleFixedCost(123.0);
        if (!sameInstanceData(fixedThenRc, rcThenFixed)) {
            violations.add("fixed-cost and RC+ derivation commutativity");
        }

        for (SolverConfig.PaperInstanceGroup group
                : SolverConfig.PaperInstanceGroup.values()) {
            PDPTWInstance prepared = Main.applyPaperInstanceGroup(
                    buildWideThreeRequestInstance(), group);
            if (prepared.isRcPlusDerived() != group.usesRcPlusRelaxation()
                    || Math.abs(prepared.getVehicleFixedCost() - group.vehicleFixedCost())
                        > TINY_TOL) {
                violations.add("paper-group preparation mapping for " + group);
                break;
            }
        }

        PDPTWInstance preparedReverse = Main.applyPaperInstanceGroup(
                buildWideThreeRequestInstance(),
                SolverConfig.PaperInstanceGroup.RC_PLUS_REVERSE);
        String config = SolverConfig.configurationLine(true, true, true, false, 6,
                10, 30.0, SolverConfig.PaperInstanceGroup.RC_PLUS_REVERSE,
                preparedReverse.getVehicleFixedCost(), preparedReverse.isRcPlusDerived());
        if (!config.contains("paperGroup=RC_PLUS_REVERSE")
                || !config.contains("rcPlusDerived=true")
                || !config.contains("rcPlusDueExtension=25.0000000")
                || !config.contains("rcPlusCapacityExtension=10.0000000")
                || !config.contains("reverseInput=true")) {
            violations.add("RC+ transformation in structured configuration");
        }

        if (violations.isEmpty()) {
            System.out.println("[OK] RC+ instance derivation: immutable due/capacity relaxation, "
                    + "duration semantics and arc rebuild");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] RC+ instance derivation: " + violation);
        }
        return violations.size();
    }

    private static boolean sameInstanceData(PDPTWInstance left, PDPTWInstance right) {
        if (!Objects.equals(left.getName(), right.getName())
                || left.getNumRequests() != right.getNumRequests()
                || left.getNumNodes() != right.getNumNodes()
                || left.getNumVehicles() != right.getNumVehicles()
                || left.isRcPlusDerived() != right.isRcPlusDerived()
                || Math.abs(left.getVehicleCapacity() - right.getVehicleCapacity()) > TINY_TOL
                || Math.abs(left.getMaxRouteDuration() - right.getMaxRouteDuration()) > TINY_TOL
                || Math.abs(left.getVehicleFixedCost() - right.getVehicleFixedCost()) > TINY_TOL) {
            return false;
        }
        for (int i = 0; i < left.getNumRequests(); i++) {
            Request leftRequest = left.getRequests().get(i);
            Request rightRequest = right.getRequests().get(i);
            if (leftRequest.getId() != rightRequest.getId()
                    || Math.abs(leftRequest.getLoad() - rightRequest.getLoad()) > TINY_TOL) {
                return false;
            }
        }
        for (int i = 0; i < left.getNumNodes(); i++) {
            Node leftNode = left.getNode(i);
            Node rightNode = right.getNode(i);
            if (leftNode.getId() != rightNode.getId()
                    || leftNode.getRequestId() != rightNode.getRequestId()
                    || leftNode.getType() != rightNode.getType()
                    || Math.abs(leftNode.getX() - rightNode.getX()) > TINY_TOL
                    || Math.abs(leftNode.getY() - rightNode.getY()) > TINY_TOL
                    || Math.abs(leftNode.getReadyTime() - rightNode.getReadyTime()) > TINY_TOL
                    || Math.abs(leftNode.getDueTime() - rightNode.getDueTime()) > TINY_TOL
                    || Math.abs(leftNode.getServiceTime() - rightNode.getServiceTime()) > TINY_TOL
                    || Math.abs(leftNode.getLoad() - rightNode.getLoad()) > TINY_TOL) {
                return false;
            }
            for (int j = 0; j < left.getNumNodes(); j++) {
                if (Math.abs(left.getTravelTime(i, j) - right.getTravelTime(i, j))
                            > TINY_TOL
                        || left.isFeasibleArc(i, j) != right.isFeasibleArc(i, j)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Probe the real B&P lifecycle on a small instance whose fleet row is
     * deliberately tightened. This is a diagnostic contract, not a claim that
     * the tiny instance reproduces a paper benchmark value.
     */
    private static int runTinyBranchAndPriceProbe() {
        System.out.println("==================================================");
        System.out.println("TINY BRANCH-AND-PRICE TREE PROBE");
        System.out.println("==================================================");

        int validationFailures = checkIntegerIncumbentValidationContract();
        if (validationFailures > 0) return validationFailures;
        int depthFirstFailures = checkDepthFirstUpBranchPreference();
        if (depthFirstFailures > 0) return depthFirstFailures;

        PDPTWInstance instance = buildFractionalThreeRequestInstance();
        pdp.branching.BranchAndPrice bap = new pdp.branching.BranchAndPrice(
                instance, null, 30, 30.0);
        bap.setEnableCuts(false);
        bap.setUseNGRoutes(false);
        pdp.branching.BranchAndPrice.BranchAndPriceResult result = bap.solve();
        String treeAggregateViolation = treePricingAggregateViolation(result);
        pdp.colgen.ColumnGenerationSolver.PricingAggregate treeAggregate =
                result.getPricingAggregate();
        List<Solution.ExperimentStatsRow> experimentRows = new ArrayList<>();
        for (BranchAndPrice.NodeRunStats node : result.getNodeRuns()) {
            experimentRows.add(Solution.ExperimentStatsRow.fromBranchNode(
                    instance.getName(), result.getTreeStatus().name(), node));
        }
        experimentRows.add(Solution.ExperimentStatsRow.fromBranchTree(
                instance.getName(), result));
        String paperStatsViolation = paperStatsRowsViolation(
                experimentRows, result.getNodeRuns().size() + 1);
        String paperHeuristicStatsViolation = paperHeuristicStatsRowsViolation(
                experimentRows, result.getNodeRuns().size() + 1);
        String treePaperLine = experimentRows.get(
                experimentRows.size() - 1).toPaperStatsLine();
        boolean paperStatsMatch = paperStatsViolation == null
                && paperHeuristicStatsViolation == null
                && samePricingAggregate(
                    experimentRows.get(experimentRows.size() - 1).getPricingAggregate(),
                    treeAggregate)
                && treePaperLine.contains(",exhaustive=true,")
                && !treePaperLine.contains(",rmpObjective=NA,");
        for (int i = 0; i < result.getNodeRuns().size() && paperStatsMatch; i++) {
            paperStatsMatch = samePricingAggregate(
                    experimentRows.get(i).getPricingAggregate(),
                    result.getNodeRuns().get(i).pricingAggregate());
        }

        boolean childTreeObserved = result.getExploredNodes() > 1
                || result.getOpenNodes() > 0;
        System.out.printf("Probe instance: %s, vehicles=%d%n",
                instance.getName(), instance.getNumVehicles());
        System.out.printf("Tree status=%s, explored=%d, open=%d, exact=%d, limited=%d, "
                        + "infeasible=%d, globalLB=%.9f%n",
                result.getTreeStatus(), result.getExploredNodes(), result.getOpenNodes(),
                result.getExactNodes(), result.getLimitedNodes(), result.getInfeasibleNodes(),
                result.getGlobalLowerBound());
        List<Integer> covered = new ArrayList<>();
        Set<Integer> served = new HashSet<>();
        double incumbentCost = 0.0;
        boolean incumbentValid = !result.getColumns().isEmpty();
        for (Column column : result.getColumns()) {
            if (column.isArtificial()) {
                incumbentValid = false;
                continue;
            }
            int[] sequence = column.getNodeSequence();
            covered.clear();
            for (int node : sequence) covered.add(node);
            if (!RouteChecker.isRouteFeasible(instance, covered)
                    || !Collections.disjoint(served, column.getServedRequests())) {
                incumbentValid = false;
            }
            served.addAll(column.getServedRequests());
            incumbentCost += column.getCost();
        }
        incumbentValid = incumbentValid
                && served.size() == instance.getNumRequests()
                && result.getColumns().size() <= instance.getNumVehicles()
                && Math.abs(incumbentCost - result.getObjectiveValue()) <= 1e-5;
        boolean treeClosed = result.getTreeStatus()
                == pdp.branching.BranchAndPrice.TreeStatus.OPTIMAL
                && result.getOpenNodes() == 0
                && result.getLimitedNodes() == 0
                && result.getExactNodes() > 0
                && result.getInfeasibleNodes() > 0
                && treeAggregateViolation == null
                && paperStatsMatch
                && treeAggregate.getLimitedCalls() == 0
                && treeAggregate.getExhaustiveCalls() == treeAggregate.getPricingCalls()
                && treeAggregate.getPhaseOneCalls() > 0
                && treeAggregate.getPhaseTwoCalls() > 0
                && treeAggregate.getGeneratedColumns() + treeAggregate.getDuplicateColumns()
                    == treeAggregate.getRoutesReturned()
                && !treeAggregate.isNgEffective()
                && !treeAggregate.isCutsEnabled()
                && treeAggregate.getActiveSrRows() == 0
                && treeAggregate.getActiveRobustRows() == 0;
        int baseTreeFailures;
        if (childTreeObserved && treeClosed && incumbentValid) {
            System.out.printf("[OK] root-fractional probe: closed tree, incumbent cost=%.9f, "
                    + "served=%d, exact=%d, limited=%d, infeasible=%d, "
                    + "prunedBound=%d, prunedInfeasible=%d%n",
                    incumbentCost, served.size(), result.getExactNodes(),
                    result.getLimitedNodes(), result.getInfeasibleNodes(),
                    result.getPrunedByBound(),
                    result.getPrunedByInfeasibility());
            baseTreeFailures = 0;
        } else {
            if (!childTreeObserved) {
                System.out.println("[LIMITED] root relaxation stayed integral; no child tree was observed");
            } else {
                System.out.printf("[FAIL] root-fractional tree contract: closed=%b, incumbentValid=%b%n",
                        treeClosed, incumbentValid);
                if (treeAggregateViolation != null) {
                    System.out.printf("[FAIL] B&P tree aggregate: %s%n",
                            treeAggregateViolation);
                }
                if (paperStatsViolation != null) {
                    System.out.printf("[FAIL] B&P PAPER_STATS: %s%n",
                            paperStatsViolation);
                }
                if (paperHeuristicStatsViolation != null) {
                    System.out.printf("[FAIL] B&P PAPER_HEURISTIC_STATS: %s%n",
                            paperHeuristicStatsViolation);
                }
            }
            baseTreeFailures = 2;
        }
        return baseTreeFailures
                + checkCutAwareFractionalChildTreeCertificate()
                + checkDefaultCapSrSeparationChildInheritanceCertificate()
                + checkSetOutflowFractionalTreeCertificate();
    }

    private static int checkDepthFirstUpBranchPreference() {
        Map<String, String> old = new LinkedHashMap<>();
        setProperty(old, "pdp.branching.nodeSelection", "DEPTH_FIRST");
        BranchAndPrice.BranchAndPriceResult result;
        try {
            PDPTWInstance instance = buildFractionalThreeRequestInstance();
            BranchAndPrice bap = new BranchAndPrice(instance, null, 2, 30.0);
            bap.setEnableCuts(false);
            bap.setUseNGRoutes(false);
            result = bap.solve();
        } finally {
            restoreProperties(old);
        }
        List<BranchAndPrice.NodeRunStats> runs = result.getNodeRuns();
        boolean valid = runs.size() >= 2
                && runs.get(0).depth() == 0
                && runs.get(1).depth() == 1
                && Boolean.TRUE.equals(runs.get(1).upBranch())
                && runs.get(1).depthFirstPriority() > runs.get(0).depthFirstPriority();
        if (valid) {
            System.out.printf("[OK] depth-first branch order: >= child first "
                            + "(node=%d priority=%d)%n",
                    runs.get(1).nodeId(), runs.get(1).depthFirstPriority());
            return 0;
        }
        System.out.println("[FAIL] depth-first >= branch preference: " + runs);
        return 1;
    }

    /**
     * Certify the same active SR/robust rows at a fractional full-master root,
     * both vehicle-count children, and the real B&P lifecycle. Separation is
     * disabled so the fixture rows remain fixed and independently auditable.
     */
    private static int checkCutAwareFractionalChildTreeCertificate() {
        PDPTWInstance instance = buildCutAwareFractionalFiveRequestInstance();
        List<TinyRoute> routes = new TinyRouteOracle(instance).enumerateAllRoutes();
        boolean routeFixtureValid = routes.size() == 21
                && servedMaskCount(routes, requestMask(0)) == 1
                && servedMaskCount(routes, requestMask(1)) == 1
                && servedMaskCount(routes, requestMask(2)) == 1
                && servedMaskCount(routes, requestMask(3)) == 1
                && servedMaskCount(routes, requestMask(4)) == 1
                && servedMaskCount(routes, requestMask(0, 1)) == 4
                && servedMaskCount(routes, requestMask(0, 2)) == 4
                && servedMaskCount(routes, requestMask(1, 2)) == 4
                && servedMaskCount(routes, requestMask(3, 4)) == 4
                && routes.stream().allMatch(route -> Math.abs(route.cost - 20.0) <= TINY_TOL);

        ActiveRowFixture fullRows = buildCutAwareTreeRows(instance, 1100);
        MasterProblem fullRoot = buildCompleteTinyMaster(instance, routes, fullRows);
        double fullRootObjective = fullRoot.solve();
        MasterActivity rootActivity = masterActivity(fullRoot, fullRows);
        boolean fullRootValid = routeFixtureValid
                && Double.isFinite(fullRootObjective)
                && Math.abs(fullRootObjective - 50.0) <= TINY_TOL
                && fullRoot.isSolutionCurrent()
                && !fullRoot.isPhaseOneActive()
                && fullRoot.getPhaseOneObjective() <= TINY_TOL
                && rootActivity.fractional()
                && Math.abs(rootActivity.fleet() - 2.5) <= TINY_TOL
                && Math.abs(rootActivity.subsetRow() - 1.0) <= TINY_TOL
                && Math.abs(rootActivity.robustRow() - 2.5) <= TINY_TOL
                && rootActivity.artificialMass() <= TINY_TOL
                && fullRoot.getPositiveRobustArtificialMass() <= TINY_TOL
                && fullRoot.getPositiveBranchArtificialMass() <= TINY_TOL
                && fullRoot.getNumConstraints() == 8
                && sameActiveRowOrder(fullRoot, fullRows);

        BranchingRule down = BranchingRule.createVehicleCountDown(
                1110, rootActivity.fleet(), 1, null);
        BranchingRule up = BranchingRule.createVehicleCountUp(
                1111, rootActivity.fleet(), 1, null);

        ActiveRowFixture fullDownRows = buildCutAwareTreeRows(
                instance, 1120, List.of(down));
        MasterProblem fullDown = buildCompleteTinyMaster(instance, routes, fullDownRows);
        double fullDownObjective = fullDown.solve();
        double fullDownPhaseObjective = fullDown.isSolutionCurrent()
                ? fullDown.getPhaseOneObjective() : Double.NaN;
        double fullDownArtificial = artificialMass(
                fullDown.getColumns(), fullDown.getSolution())
                + fullDown.getPositiveRobustArtificialMass()
                + fullDown.getPositiveBranchArtificialMass();
        boolean fullDownInfeasible = Math.abs(fullDownObjective - 0.5) <= TINY_TOL
                && fullDown.isSolutionCurrent()
                && fullDown.isPhaseOneActive()
                && Math.abs(fullDownPhaseObjective - 0.5) <= TINY_TOL
                && artificialMass(fullDown.getColumns(), fullDown.getSolution()) <= TINY_TOL
                && fullDown.getPositiveRobustArtificialMass() <= TINY_TOL
                && Math.abs(fullDown.getPositiveBranchArtificialMass() - 0.5) <= TINY_TOL
                && Math.abs(fullDownArtificial - 0.5) <= TINY_TOL
                && fullDown.getNumConstraints() == 9
                && sameActiveRowOrder(fullDown, fullDownRows);

        ActiveRowFixture fullUpRows = buildCutAwareTreeRows(
                instance, 1130, List.of(up));
        MasterProblem fullUp = buildCompleteTinyMaster(instance, routes, fullUpRows);
        double fullUpObjective = fullUp.solve();
        MasterActivity fullUpActivity = masterActivity(fullUp, fullUpRows);
        boolean fullUpValid = Double.isFinite(fullUpObjective)
                && Math.abs(fullUpObjective - 60.0) <= TINY_TOL
                && fullUp.isSolutionCurrent()
                && !fullUp.isPhaseOneActive()
                && fullUp.getPhaseOneObjective() <= TINY_TOL
                && Math.abs(fullUpActivity.fleet() - 3.0) <= TINY_TOL
                && Math.abs(fullUpActivity.subsetRow() - 1.0) <= TINY_TOL
                && Math.abs(fullUpActivity.robustRow() - 3.0) <= TINY_TOL
                && fullUpActivity.artificialMass() <= TINY_TOL
                && fullUp.getPositiveRobustArtificialMass() <= TINY_TOL
                && fullUp.getPositiveBranchArtificialMass() <= TINY_TOL
                && fullUp.getNumConstraints() == 9
                && sameActiveRowOrder(fullUp, fullUpRows);

        ActiveRowFixture rootCgRows = buildCutAwareTreeRows(instance, 1140);
        pdp.colgen.ColumnGenerationSolver rootCg = configuredCutAwareTreeCg(
                instance, rootCgRows);
        pdp.colgen.ColumnGenerationSolver.CGResult rootResult = rootCg.solve();
        MasterActivity cgRootActivity = masterActivity(
                rootResult.getColumns(), rootResult.getSolution(), rootCgRows);
        boolean rootCgValid = rootResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                && rootResult.isLowerBoundProven()
                && rootResult.hasCurrentRmpSolution()
                && rootResult.getLastPricingResult() != null
                && rootResult.getLastPricingResult().isExhaustive()
                && rootResult.getModelVersion() == rootResult.getSolvedVersion()
                && Math.abs(rootResult.getObjectiveValue() - fullRootObjective) <= TINY_TOL
                && cgRootActivity.fractional()
                && Math.abs(cgRootActivity.fleet() - rootActivity.fleet()) <= TINY_TOL
                && Math.abs(cgRootActivity.subsetRow() - 1.0) <= TINY_TOL
                && Math.abs(cgRootActivity.robustRow() - 2.5) <= TINY_TOL
                && rootResult.getPositiveArtificialMass() <= TINY_TOL
                && rootResult.getPositiveRobustArtificialMass() <= TINY_TOL
                && rootResult.getPositiveBranchArtificialMass() <= TINY_TOL
                && rootResult.getNumConstraints() == 8
                && sameActiveRowOrder(rootResult, rootCgRows);

        ActiveRowFixture downCgRows = buildCutAwareTreeRows(
                instance, 1150, List.of(down));
        pdp.colgen.ColumnGenerationSolver downCg = configuredCutAwareTreeCg(
                instance, downCgRows);
        pdp.colgen.ColumnGenerationSolver.CGResult downResult = downCg.solve();
        double downArtificial = downResult.getPositiveArtificialMass()
                + downResult.getPositiveRobustArtificialMass()
                + downResult.getPositiveBranchArtificialMass();
        boolean downCgValid = downResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.RMP_INFEASIBLE
                && downResult.isInfeasibilityProven()
                && downResult.getInfeasibilityProof()
                    == pdp.colgen.ColumnGenerationSolver.InfeasibilityProof.EXHAUSTIVE_PHASE_ONE
                && downResult.hasCurrentRmpSolution()
                && downResult.getLastPricingResult() != null
                && downResult.getLastPricingResult().isExhaustive()
                && Math.abs(downResult.getObjectiveValue() - 0.5) <= TINY_TOL
                && downResult.getPositiveArtificialMass() <= TINY_TOL
                && downResult.getPositiveRobustArtificialMass() <= TINY_TOL
                && Math.abs(downResult.getPositiveBranchArtificialMass() - 0.5) <= TINY_TOL
                && Math.abs(downArtificial - 0.5) <= TINY_TOL
                && !downResult.isLowerBoundProven()
                && downResult.getNumConstraints() == 9
                && sameActiveRowOrder(downResult, downCgRows);

        ActiveRowFixture upCgRows = buildCutAwareTreeRows(
                instance, 1160, List.of(up));
        pdp.colgen.ColumnGenerationSolver upCg = configuredCutAwareTreeCg(
                instance, upCgRows);
        pdp.colgen.ColumnGenerationSolver.CGResult upResult = upCg.solve();
        MasterActivity upCgActivity = masterActivity(
                upResult.getColumns(), upResult.getSolution(), upCgRows);
        boolean upCgValid = upResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                && upResult.isLowerBoundProven()
                && upResult.hasCurrentRmpSolution()
                && upResult.getLastPricingResult() != null
                && upResult.getLastPricingResult().isExhaustive()
                && Math.abs(upResult.getObjectiveValue() - fullUpObjective) <= TINY_TOL
                && Math.abs(upCgActivity.fleet() - 3.0) <= TINY_TOL
                && Math.abs(upCgActivity.subsetRow() - 1.0) <= TINY_TOL
                && Math.abs(upCgActivity.robustRow() - 3.0) <= TINY_TOL
                && upResult.getPositiveArtificialMass() <= TINY_TOL
                && upResult.getPositiveRobustArtificialMass() <= TINY_TOL
                && upResult.getPositiveBranchArtificialMass() <= TINY_TOL
                && upResult.getNumConstraints() == 9
                && sameActiveRowOrder(upResult, upCgRows);

        ActiveRowFixture treeRows = buildCutAwareTreeRows(instance, 1170);
        TrackingCutManager treeManager = trackingCutManager(instance, treeRows);
        BranchAndPrice bap = new BranchAndPrice(instance, treeManager, 30, 30.0);
        bap.setEnableCuts(false);
        bap.setEnableRobustCuts(false);
        bap.setUseNGRoutes(false);
        BranchAndPrice.BranchAndPriceResult treeResult = bap.solve();

        TrackingCutManager rcStageManager = trackingCutManager(instance, treeRows);
        BranchAndPrice rcStageBap = new BranchAndPrice(instance, rcStageManager, 1, 30.0);
        rcStageBap.setPaperInstanceGroup(SolverConfig.PaperInstanceGroup.RC);
        rcStageBap.setEnableCuts(true);
        rcStageBap.setEnableRobustCuts(true);
        rcStageBap.setUseNGRoutes(false);
        BranchAndPrice.BranchAndPriceResult rcStageTree = rcStageBap.solve();
        BranchAndPrice.NodeRunStats rcRoot = rcStageTree.getNodeRuns().stream()
                .filter(node -> node.depth() == 0).findFirst().orElse(null);
        boolean rcStageAValid = rcRoot != null
                && rcRoot.stageACalls() == 1
                && rcRoot.stageBCalls() == 0
                && rcRoot.cgPasses() == 1
                && Math.abs(rcRoot.stageAVehicleActivity() - 2.5) <= TINY_TOL
                && rcRoot.activeSrRows() == 1
                && rcRoot.activeRobustRows() == 1
                && rcRoot.currentRmpSolution()
                && rcRoot.modelVersion() == rcRoot.solvedVersion()
                && Boolean.TRUE.equals(rcRoot.finalPricingExhaustive())
                && rcStageManager.srSeparationCalls == 0
                && rcStageManager.roundedCapacitySeparationCalls == 0
                && rcStageManager.twoPathSeparationCalls == 0
                && !rcStageTree.getBranchEvents().isEmpty()
                && rcStageTree.getBranchEvents().get(0).type()
                    == BranchingRule.BranchType.VEHICLE_COUNT
                && Math.abs(rcStageTree.getBranchEvents().get(0).activity() - 2.5)
                    <= TINY_TOL;

        Map<String, String> limitedProperties = new LinkedHashMap<>();
        setProperty(limitedProperties, "pdp.pricing.maxLabels", "1");
        setProperty(limitedProperties, "pdp.pricing.timeLimitMs", "-1");
        setProperty(limitedProperties, "pdp.pricing.mergeTimeLimitMs", "-1");
        setProperty(limitedProperties, "pdp.pricing.maxMergePairs", "0");
        BranchAndPrice.BranchAndPriceResult rcLimitedTree;
        try {
            TrackingCutManager limitedManager = trackingCutManager(instance, treeRows);
            BranchAndPrice limitedBap = new BranchAndPrice(instance, limitedManager, 30, 30.0);
            limitedBap.setPaperInstanceGroup(SolverConfig.PaperInstanceGroup.RC);
            limitedBap.setEnableCuts(true);
            limitedBap.setEnableRobustCuts(true);
            limitedBap.setUseNGRoutes(false);
            rcLimitedTree = limitedBap.solve();
        } finally {
            restoreProperties(limitedProperties);
        }
        BranchAndPrice.NodeRunStats limitedRoot = rcLimitedTree.getNodeRuns().stream()
                .filter(node -> node.depth() == 0).findFirst().orElse(null);
        boolean rcLimitedValid = limitedRoot != null
                && limitedRoot.stageACalls() == 1
                && limitedRoot.stageBCalls() == 0
                && !limitedRoot.lowerBoundProven()
                && limitedRoot.positiveArtificialMass() > TINY_TOL
                && rcLimitedTree.getTreeStatus() == BranchAndPrice.TreeStatus.PRICING_LIMITED
                && rcLimitedTree.getBranchEvents().isEmpty()
                && rcLimitedTree.getOpenNodes() == 1;
        String treeAggregateViolation = treePricingAggregateViolation(treeResult);
        pdp.colgen.ColumnGenerationSolver.PricingAggregate treeAggregate =
                treeResult.getPricingAggregate();
        IncumbentAudit incumbent = auditIncumbent(instance, treeResult, treeRows);
        boolean treeValid = treeResult.getTreeStatus() == BranchAndPrice.TreeStatus.OPTIMAL
                && treeResult.getExploredNodes() >= 3
                && treeResult.getOpenNodes() == 0
                && treeResult.getLimitedNodes() == 0
                && treeResult.getExactNodes() >= 2
                && treeResult.getInfeasibleNodes() >= 1
                && treeResult.getPrunedByInfeasibility() >= 1
                && treeManager.cutReads == 2 * treeResult.getExploredNodes()
                && treeManager.robustReads == 2 * treeResult.getExploredNodes()
                && treeManager.srSeparationCalls == 0
                && treeManager.roundedCapacitySeparationCalls == 0
                && treeManager.twoPathSeparationCalls == 0
                && Math.abs(treeResult.getObjectiveValue() - fullUpObjective) <= TINY_TOL
                && Math.abs(treeResult.getGlobalLowerBound() - fullUpObjective) <= 1e-5
                && incumbent.valid()
                && Math.abs(incumbent.cost() - fullUpObjective) <= TINY_TOL
                && treeAggregateViolation == null
                && treeAggregate.getLimitedCalls() == 0
                && treeAggregate.getExhaustiveCalls() == treeAggregate.getPricingCalls()
                && treeAggregate.getPhaseOneCalls() > 0
                && treeAggregate.getPhaseTwoCalls() > 0
                && treeAggregate.getGeneratedColumns() + treeAggregate.getDuplicateColumns()
                    == treeAggregate.getRoutesReturned()
                && !treeAggregate.isNgEffective()
                && !treeAggregate.isCutsEnabled()
                && treeAggregate.getActiveSrRows() == 1
                && treeAggregate.getActiveRobustRows() == 1;

        fullRoot.dispose();
        fullDown.dispose();
        fullUp.dispose();

        int failures = 0;
        if (!fullRootValid || !fullDownInfeasible || !fullUpValid) {
            System.out.printf("[FAIL] cut-aware full-master tree fixture: routes=%d fixture=%b "
                            + "root=%.9f fleet=%.9f SR=%.9f robust=%.9f fractional=%b "
                            + "downPhaseI=%.9g downArtificial=%.9g up=%.9f%n",
                    routes.size(), routeFixtureValid, fullRootObjective, rootActivity.fleet(),
                    rootActivity.subsetRow(), rootActivity.robustRow(), rootActivity.fractional(),
                    fullDownPhaseObjective, fullDownArtificial, fullUpObjective);
            failures++;
        }
        if (!rootCgValid || !downCgValid || !upCgValid) {
            System.out.printf("[FAIL] cut-aware child CG certificate: root=%s/%.9f "
                            + "down=%s/%s/artificial=%.9g up=%s/%.9f%n",
                    rootResult.getStatus(), rootResult.getObjectiveValue(),
                    downResult.getStatus(), downResult.getInfeasibilityProof(), downArtificial,
                    upResult.getStatus(), upResult.getObjectiveValue());
            failures++;
        }
        if (!treeValid || !rcStageAValid || !rcLimitedValid) {
            System.out.printf("[FAIL] cut-aware B&P tree: status=%s explored=%d open=%d "
                            + "exact=%d limited=%d infeasible=%d objective=%.9f "
                            + "globalLB=%.9f incumbent=%b/%.9f rowReads=%d/%d "
                            + "separation=%d/%d/%d%n",
                    treeResult.getTreeStatus(), treeResult.getExploredNodes(),
                    treeResult.getOpenNodes(), treeResult.getExactNodes(),
                    treeResult.getLimitedNodes(), treeResult.getInfeasibleNodes(),
                    treeResult.getObjectiveValue(), treeResult.getGlobalLowerBound(),
                    incumbent.valid(), incumbent.cost(), treeManager.cutReads,
                    treeManager.robustReads, treeManager.srSeparationCalls,
                    treeManager.roundedCapacitySeparationCalls,
                    treeManager.twoPathSeparationCalls);
            if (!rcStageAValid) {
                System.out.printf("[FAIL] RC Stage A root: node=%s separation=%d/%d/%d events=%s%n",
                        rcRoot, rcStageManager.roundedCapacitySeparationCalls,
                        rcStageManager.twoPathSeparationCalls,
                        rcStageManager.srSeparationCalls, rcStageTree.getBranchEvents());
            }
            if (!rcLimitedValid) {
                System.out.printf("[FAIL] RC limited Stage A: node=%s status=%s events=%s open=%d%n",
                        limitedRoot, rcLimitedTree.getTreeStatus(),
                        rcLimitedTree.getBranchEvents(), rcLimitedTree.getOpenNodes());
            }
            if (treeAggregateViolation != null) {
                System.out.printf("[FAIL] cut-aware tree aggregate: %s%n",
                        treeAggregateViolation);
            }
            failures++;
        }
        if (failures == 0) {
            System.out.printf("[OK] cut-aware fractional child tree: routes=%d, root=%.9f "
                            + "fleet=%.1f, up=%.9f, nodes=%d, exact=%d, limited=%d, "
                            + "infeasible=%d, SR=%.1f, robust=%.1f, incumbent=%.9f, "
                            + "rowReads=%d/%d%n",
                    routes.size(), fullRootObjective, rootActivity.fleet(), fullUpObjective,
                    treeResult.getExploredNodes(), treeResult.getExactNodes(),
                    treeResult.getLimitedNodes(), treeResult.getInfeasibleNodes(),
                    rootActivity.subsetRow(), rootActivity.robustRow(), incumbent.cost(),
                    treeManager.cutReads, treeManager.robustReads);
        }
        return failures;
    }

    /**
     * Exercise real SR separation and the shared-cut lifecycle with the default
     * cut cap. A fractional K3 is the unique violated triple, while a chordless
     * C5 remains fractional after that cut and forces vehicle-count branching.
     */
    private static int checkDefaultCapSrSeparationChildInheritanceCertificate() {
        PDPTWInstance instance = buildSeparatedCutFractionalEightRequestInstance();
        List<TinyRoute> routes = new TinyRouteOracle(instance).enumerateAllRoutes();
        ActiveRowFixture emptyRows = new ActiveRowFixture(
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        SubsetRowCut triangleA = new SubsetRowCut(1300, Set.of(0, 1, 2), 2);
        int[][] pairMasks = {
                {0, 1}, {0, 2}, {1, 2},
                {3, 4}, {4, 5}, {5, 6}, {6, 7}, {7, 3}
        };
        Set<Integer> expectedMasks = new HashSet<>();
        boolean routeFixtureValid = routes.size() == 40;
        for (int r = 0; r < instance.getNumRequests(); r++) {
            int mask = requestMask(r);
            expectedMasks.add(mask);
            routeFixtureValid &= servedMaskCount(routes, mask) == 1;
        }
        for (int[] pair : pairMasks) {
            int mask = requestMask(pair[0], pair[1]);
            expectedMasks.add(mask);
            routeFixtureValid &= servedMaskCount(routes, mask) == 4;
        }
        double pentagonEdgeCost = 20.0 + 20.0 * Math.sin(Math.toRadians(36.0));
        for (TinyRoute route : routes) {
            double expectedCost;
            if ((route.servedMask & requestMask(0, 1, 2)) != 0) {
                expectedCost = 80.0;
            } else if (Integer.bitCount(route.servedMask) == 1) {
                expectedCost = 20.0;
            } else {
                expectedCost = pentagonEdgeCost;
            }
            routeFixtureValid &= expectedMasks.contains(route.servedMask)
                    && Math.abs(route.cost - expectedCost) <= 1e-6;
        }

        MasterProblem fullRoot = buildCompleteTinyMaster(instance, routes, emptyRows);
        double rootObjective = fullRoot.solve();
        MasterActivity rootActivity = masterActivity(fullRoot, emptyRows);
        double triangleAActivity = subsetRowActivity(
                fullRoot.getColumns(), fullRoot.getSolution(), triangleA);
        boolean fullRootValid = routeFixtureValid
                && Math.abs(rootObjective - 199.389262614624) <= 1e-6
                && rootActivity.fractional()
                && Math.abs(rootActivity.fleet() - 4.0) <= TINY_TOL
                && Math.abs(triangleAActivity - 1.5) <= TINY_TOL
                && fullRoot.getPhaseOneObjective() <= TINY_TOL
                && artificialMass(fullRoot.getColumns(), fullRoot.getSolution()) <= TINY_TOL
                && fullRoot.getNumConstraints() == 9;

        ActiveRowFixture cutRows = new ActiveRowFixture(
                List.of(triangleA), Collections.emptyList(), Collections.emptyList());
        MasterProblem fullCutRoot = buildCompleteTinyMaster(instance, routes, cutRows);
        double cutObjective = fullCutRoot.solve();
        MasterActivity cutActivity = masterActivity(fullCutRoot, cutRows);
        boolean fullCutValid = Math.abs(cutObjective - 239.389262614624) <= 1e-6
                && cutActivity.fractional()
                && Math.abs(cutActivity.fleet() - 4.5) <= TINY_TOL
                && Math.abs(cutActivity.subsetRow() - 1.0) <= TINY_TOL
                && fullCutRoot.getPhaseOneObjective() <= TINY_TOL
                && artificialMass(fullCutRoot.getColumns(),
                    fullCutRoot.getSolution()) <= TINY_TOL
                && fullCutRoot.getNumConstraints() == 10
                && sameActiveRowOrder(fullCutRoot, cutRows);

        BranchingRule down = BranchingRule.createVehicleCountDown(
                1310, cutActivity.fleet(), 1, null);
        BranchingRule up = BranchingRule.createVehicleCountUp(
                1311, cutActivity.fleet(), 1, null);
        ActiveRowFixture downRows = new ActiveRowFixture(
                List.of(triangleA), Collections.emptyList(), List.of(down));
        ActiveRowFixture upRows = new ActiveRowFixture(
                List.of(triangleA), Collections.emptyList(), List.of(up));
        MasterProblem fullDown = buildCompleteTinyMaster(instance, routes, downRows);
        double downObjective = fullDown.solve();
        double downArtificial = artificialMass(fullDown.getColumns(), fullDown.getSolution())
                + fullDown.getPositiveRobustArtificialMass()
                + fullDown.getPositiveBranchArtificialMass();
        boolean fullDownValid = fullDown.isPhaseOneActive()
                && Math.abs(downObjective - 0.5) <= TINY_TOL
                && Math.abs(fullDown.getPhaseOneObjective() - 0.5) <= TINY_TOL
                && Math.abs(downArtificial - 0.5) <= TINY_TOL
                && fullDown.getNumConstraints() == 11
                && sameActiveRowOrder(fullDown, downRows);
        MasterProblem fullUp = buildCompleteTinyMaster(instance, routes, upRows);
        double integerObjective = fullUp.solve();
        MasterActivity upActivity = masterActivity(fullUp, upRows);
        boolean fullUpValid = !fullUp.isPhaseOneActive()
                && Math.abs(integerObjective - 243.511410091699) <= 1e-6
                && !upActivity.fractional()
                && Math.abs(upActivity.fleet() - 5.0) <= TINY_TOL
                && Math.abs(upActivity.subsetRow() - 1.0) <= TINY_TOL
                && artificialMass(fullUp.getColumns(), fullUp.getSolution()) <= TINY_TOL
                && fullUp.getPositiveBranchArtificialMass() <= TINY_TOL
                && fullUp.getNumConstraints() == 11
                && sameActiveRowOrder(fullUp, upRows);

        TrackingCutManager rootManager = new TrackingCutManager(instance);
        pdp.colgen.ColumnGenerationSolver rootCg = configuredTinyCg(instance);
        rootCg.setEnableCuts(true);
        rootCg.setCutManager(rootManager);
        pdp.colgen.ColumnGenerationSolver.CGResult rootResult = rootCg.solve();
        List<SubsetRowCut> rootCuts = rootResult.getActiveCuts();
        ActiveRowFixture separatedRootRows = new ActiveRowFixture(
                rootCuts, Collections.emptyList(), Collections.emptyList());
        MasterActivity cgRootActivity = masterActivity(
                rootResult.getColumns(), rootResult.getSolution(), separatedRootRows);
        boolean rootCgValid = rootCuts.size() == 1
                && isFixtureTriangleCut(rootCuts.get(0))
                && exactCgMatches(rootResult, cutObjective, 10, separatedRootRows)
                && cgRootActivity.fractional()
                && Math.abs(cgRootActivity.fleet() - 4.5) <= TINY_TOL
                && Math.abs(cgRootActivity.subsetRow() - 1.0) <= TINY_TOL
                && rootManager.srSeparationCalls >= 1
                && rootManager.getMaxCuts() == CutManager.DEFAULT_MAX_CUTS
                && rootManager.getNumCuts() == 1
                && rootManager.separatedSubsets.size() == 1
                && isFixtureTriangleSubset(rootManager.separatedSubsets.get(0))
                && Math.abs(rootManager.separatedViolations.get(0) - 0.5) <= TINY_TOL
                && rootResult.getPricingAggregate().getSrRowsAdded() == 1
                && rootResult.getPricingAggregate().isCutsEnabled()
                && rootResult.getPricingAggregate().getActiveSrRows() == 1;

        TrackingCutManager treeManager = new TrackingCutManager(instance, true);
        BranchAndPrice bap = new BranchAndPrice(instance, treeManager, 30, 30.0);
        bap.setPaperInstanceGroup(SolverConfig.PaperInstanceGroup.RC);
        bap.setEnableCuts(true);
        bap.setEnableRobustCuts(true);
        bap.setUseNGRoutes(false);
        BranchAndPrice.BranchAndPriceResult tree = bap.solve();

        TrackingCutManager llManager = new TrackingCutManager(instance, true);
        BranchAndPrice llBap = new BranchAndPrice(instance, llManager, 1, 30.0);
        llBap.setPaperInstanceGroup(SolverConfig.PaperInstanceGroup.LL);
        llBap.setEnableCuts(true);
        llBap.setEnableRobustCuts(true);
        llBap.setUseNGRoutes(false);
        BranchAndPrice.BranchAndPriceResult llTree = llBap.solve();
        BranchAndPrice.NodeRunStats llRoot = llTree.getNodeRuns().stream()
                .filter(node -> node.depth() == 0).findFirst().orElse(null);
        boolean llSingleStageValid = llRoot != null
                && llRoot.stageACalls() == 0
                && llRoot.stageBCalls() == 0
                && llRoot.cgPasses() == 1
                && llManager.separationOrder.size() >= 3
                && llManager.separationOrder.subList(0, 3)
                    .equals(List.of("RCI", "2PATH", "SR"))
                && !llTree.getBranchEvents().isEmpty()
                && llTree.getBranchEvents().get(0).type()
                    == BranchingRule.BranchType.VEHICLE_COUNT
                && Math.abs(llTree.getBranchEvents().get(0).activity() - 4.5)
                    <= TINY_TOL;
        List<SubsetRowCut> treeCuts = treeManager.getCuts();
        ActiveRowFixture treeRows = new ActiveRowFixture(
                treeCuts, Collections.emptyList(), Collections.emptyList());
        IncumbentAudit incumbent = auditIncumbent(instance, tree, treeRows);
        List<BranchAndPrice.NodeRunStats> nodeRuns = tree.getNodeRuns();
        BranchAndPrice.NodeRunStats rootRun = nodeRuns.stream()
                .filter(node -> node.depth() == 0).findFirst().orElse(null);
        boolean rootStagesValid = rootRun != null
                && rootRun.stageACalls() == 1
                && rootRun.stageBCalls() == 1
                && rootRun.cgPasses() == 2
                && Math.abs(rootRun.stageAVehicleActivity() - 4.0) <= TINY_TOL;
        boolean rootRunHasCut = nodeRuns.stream().anyMatch(node ->
                node.depth() == 0 && node.activeSrRows() == 1
                        && node.activeBranchRows() == 0
                        && node.lowerBoundProven()
                        && "PROVEN".equals(node.nodeStatus())
                        && Boolean.TRUE.equals(node.finalPricingExhaustive()));
        boolean childInheritedCut = nodeRuns.stream().anyMatch(node ->
                node.depth() >= 1 && node.activeSrRows() == 1
                        && node.activeBranchRows() >= 1
                        && ("PROVEN".equals(node.nodeStatus())
                            || "INFEASIBLE".equals(node.nodeStatus()))
                        && Boolean.TRUE.equals(node.finalPricingExhaustive()));
        List<BranchAndPrice.BranchEvent> events = tree.getBranchEvents();
        boolean branchTraceValid = !events.isEmpty()
                && events.get(0).type() == BranchingRule.BranchType.VEHICLE_COUNT
                && events.get(0).depth() == 0
                && Math.abs(events.get(0).activity() - 4.5) <= TINY_TOL
                && Math.abs(events.get(0).downRhs() - 4.0) <= TINY_TOL
                && Math.abs(events.get(0).upRhs() - 5.0) <= TINY_TOL;
        String treeAggregateViolation = treePricingAggregateViolation(tree);
        pdp.colgen.ColumnGenerationSolver.PricingAggregate treeAggregate =
                tree.getPricingAggregate();
        boolean treeValid = treeCuts.size() == 1
                && isFixtureTriangleCut(treeCuts.get(0))
                && treeManager.srSeparationCalls >= 1
                && treeManager.getMaxCuts() == CutManager.DEFAULT_MAX_CUTS
                && treeManager.getNumCuts() == 1
                && treeManager.separatedSubsets.size() == 1
                && isFixtureTriangleSubset(treeManager.separatedSubsets.get(0))
                && Math.abs(treeManager.separatedViolations.get(0) - 0.5) <= TINY_TOL
                && rootRunHasCut
                && rootStagesValid
                && llSingleStageValid
                && treeManager.separationOrder.size() >= 3
                && treeManager.separationOrder.subList(0, 3)
                    .equals(List.of("RCI", "2PATH", "SR"))
                && childInheritedCut
                && branchTraceValid
                && tree.getTreeStatus() == BranchAndPrice.TreeStatus.OPTIMAL
                && tree.getExploredNodes() >= 3
                && tree.getOpenNodes() == 0
                && tree.getLimitedNodes() == 0
                && tree.getInfeasibleNodes() >= 1
                && Math.abs(tree.getObjectiveValue() - integerObjective) <= 1e-6
                && Math.abs(tree.getGlobalLowerBound() - integerObjective) <= 1e-5
                && incumbent.valid()
                && Math.abs(incumbent.cost() - integerObjective) <= 1e-6
                && treeAggregateViolation == null
                && treeAggregate.getLimitedCalls() == 0
                && treeAggregate.getExhaustiveCalls() == treeAggregate.getPricingCalls()
                && treeAggregate.getSrRowsAdded() == 1
                && treeAggregate.isCutsEnabled()
                && treeAggregate.getActiveSrRows() == 1
                && treeAggregate.getActiveRobustRows() == 0;

        fullRoot.dispose();
        fullCutRoot.dispose();
        fullDown.dispose();
        fullUp.dispose();

        int failures = 0;
        if (!fullRootValid || !fullCutValid || !fullDownValid || !fullUpValid) {
            System.out.printf("[FAIL] separated-cut full-master fixture: routes=%d "
                            + "root=%.9f/fleet=%.9f triangle=%.9f "
                            + "cut=%.9f/fleet=%.9f down=%.9f/artificial=%.9f up=%.9f%n",
                    routes.size(), rootObjective, rootActivity.fleet(),
                    triangleAActivity, cutObjective, cutActivity.fleet(),
                    downObjective, downArtificial, integerObjective);
            failures++;
        }
        if (!rootCgValid) {
            System.out.printf("[FAIL] real SR root CG: status=%s objective=%.9f "
                            + "fleet=%.9f cuts=%s calls=%d violations=%s%n",
                    rootResult.getStatus(), rootResult.getObjectiveValue(),
                    cgRootActivity.fleet(), rootCuts, rootManager.srSeparationCalls,
                    rootManager.separatedViolations);
            failures++;
        }
        if (!treeValid) {
            System.out.printf("[FAIL] real SR child lifecycle: status=%s explored=%d "
                            + "limited=%d infeasible=%d objective=%.9f globalLB=%.9f "
                            + "cuts=%s calls=%d rootCut=%b childCut=%b events=%s%n",
                    tree.getTreeStatus(), tree.getExploredNodes(), tree.getLimitedNodes(),
                    tree.getInfeasibleNodes(), tree.getObjectiveValue(),
                    tree.getGlobalLowerBound(), treeCuts, treeManager.srSeparationCalls,
                    rootRunHasCut, childInheritedCut, events);
            if (treeAggregateViolation != null) {
                System.out.printf("[FAIL] real SR tree aggregate: %s%n",
                        treeAggregateViolation);
            }
            failures++;
        }
        if (failures == 0) {
            System.out.printf("[OK] default-cap real SR child lifecycle: routes=%d "
                            + "root=%.1f cut=%.1f/fleet=%.1f violation=%.1f "
                            + "integer=%.1f nodes=%d childInherited=%b cut=%s%n",
                    routes.size(), rootObjective, cutObjective, cgRootActivity.fleet(),
                    rootManager.separatedViolations.get(0), integerObjective,
                    tree.getExploredNodes(), childInheritedCut,
                    treeCuts.get(0).getSubsetRequests());
        }
        return failures;
    }

    /**
     * Certify the production hierarchy after the fleet activity becomes
     * integer: SET_OUTFLOW at the root, then vehicle-count branching below its
     * feasible fractional child. Two incompatible three-request clusters make
     * the root route count exactly three while both odd-cycle covers remain
     * fractional.
     */
    private static int checkSetOutflowFractionalTreeCertificate() {
        PDPTWInstance instance = buildSetOutflowFractionalSixRequestInstance();
        List<TinyRoute> routes = new TinyRouteOracle(instance).enumerateAllRoutes();
        ActiveRowFixture emptyRows = new ActiveRowFixture(
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        boolean routeFixtureValid = routes.size() == 30
                && servedMaskCount(routes, requestMask(0)) == 1
                && servedMaskCount(routes, requestMask(1)) == 1
                && servedMaskCount(routes, requestMask(2)) == 1
                && servedMaskCount(routes, requestMask(3)) == 1
                && servedMaskCount(routes, requestMask(4)) == 1
                && servedMaskCount(routes, requestMask(5)) == 1
                && servedMaskCount(routes, requestMask(0, 1)) == 4
                && servedMaskCount(routes, requestMask(0, 2)) == 4
                && servedMaskCount(routes, requestMask(1, 2)) == 4
                && servedMaskCount(routes, requestMask(3, 4)) == 4
                && servedMaskCount(routes, requestMask(3, 5)) == 4
                && servedMaskCount(routes, requestMask(4, 5)) == 4;

        MasterProblem fullRoot = buildCompleteTinyMaster(instance, routes, emptyRows);
        double rootObjective = fullRoot.solve();
        MasterActivity rootActivity = masterActivity(fullRoot, emptyRows);
        BitSet expectedSet = bitSet(1, 2, 3, 4, 5, 6, 7);
        double rootOutflow = setOutflowActivity(
                fullRoot.getColumns(), fullRoot.getSolution(), expectedSet, instance);
        boolean rootValid = routeFixtureValid
                && Math.abs(rootObjective - 68.099751242242) <= 1e-6
                && rootActivity.fractional()
                && Math.abs(rootActivity.fleet() - 3.0) <= TINY_TOL
                && Math.abs(rootOutflow - 2.5) <= TINY_TOL
                && fullRoot.getPhaseOneObjective() <= TINY_TOL
                && artificialMass(fullRoot.getColumns(), fullRoot.getSolution()) <= TINY_TOL
                && fullRoot.getNumConstraints() == 7;

        BranchingRule setDown = BranchingRule.createSetOutflowDown(
                1200, expectedSet, rootOutflow, 1, null);
        BranchingRule setUp = BranchingRule.createSetOutflowUp(
                1201, expectedSet, rootOutflow, 1, null);
        ActiveRowFixture downRows = new ActiveRowFixture(
                Collections.emptyList(), Collections.emptyList(), List.of(setDown));
        ActiveRowFixture upRows = new ActiveRowFixture(
                Collections.emptyList(), Collections.emptyList(), List.of(setUp));

        MasterProblem fullDown = buildCompleteTinyMaster(instance, routes, downRows);
        double downObjective = fullDown.solve();
        boolean downValid = fullDown.isPhaseOneActive()
                && Math.abs(downObjective - 0.5) <= TINY_TOL
                && Math.abs(fullDown.getPhaseOneObjective() - 0.5) <= TINY_TOL
                && Math.abs(artificialMass(fullDown.getColumns(), fullDown.getSolution())
                    - 0.5) <= TINY_TOL
                && fullDown.getPositiveRobustArtificialMass() <= TINY_TOL
                && fullDown.getPositiveBranchArtificialMass() <= TINY_TOL
                && fullDown.getNumConstraints() == 8
                && sameActiveRowOrder(fullDown, downRows);

        MasterProblem fullUp = buildCompleteTinyMaster(instance, routes, upRows);
        double upObjective = fullUp.solve();
        MasterActivity upActivity = masterActivity(fullUp, upRows);
        double upOutflow = setOutflowActivity(
                fullUp.getColumns(), fullUp.getSolution(), expectedSet, instance);
        boolean upValid = !fullUp.isPhaseOneActive()
                && Math.abs(upObjective - 73.074813431681) <= 1e-6
                && upActivity.fractional()
                && Math.abs(upActivity.fleet() - 3.25) <= TINY_TOL
                && Math.abs(upOutflow - 3.0) <= TINY_TOL
                && artificialMass(fullUp.getColumns(), fullUp.getSolution()) <= TINY_TOL
                && fullUp.getPositiveBranchArtificialMass() <= TINY_TOL
                && fullUp.getNumConstraints() == 8
                && sameActiveRowOrder(fullUp, upRows);

        BranchingRule vehicleDown = BranchingRule.createVehicleCountDown(
                1202, upActivity.fleet(), 2, setUp);
        BranchingRule vehicleUp = BranchingRule.createVehicleCountUp(
                1203, upActivity.fleet(), 2, setUp);
        ActiveRowFixture vehicleDownRows = new ActiveRowFixture(
                Collections.emptyList(), Collections.emptyList(),
                List.of(setUp, vehicleDown));
        ActiveRowFixture vehicleUpRows = new ActiveRowFixture(
                Collections.emptyList(), Collections.emptyList(),
                List.of(setUp, vehicleUp));

        MasterProblem fullVehicleDown = buildCompleteTinyMaster(
                instance, routes, vehicleDownRows);
        double vehicleDownObjective = fullVehicleDown.solve();
        boolean vehicleDownValid = fullVehicleDown.isPhaseOneActive()
                && Math.abs(vehicleDownObjective - 0.25) <= TINY_TOL
                && Math.abs(fullVehicleDown.getPhaseOneObjective() - 0.25) <= TINY_TOL
                && artificialMass(fullVehicleDown.getColumns(),
                    fullVehicleDown.getSolution()) <= TINY_TOL
                && Math.abs(fullVehicleDown.getPositiveBranchArtificialMass()
                    - 0.25) <= TINY_TOL
                && fullVehicleDown.getNumConstraints() == 9
                && sameActiveRowOrder(fullVehicleDown, vehicleDownRows);

        MasterProblem fullVehicleUp = buildCompleteTinyMaster(
                instance, routes, vehicleUpRows);
        double integerObjective = fullVehicleUp.solve();
        MasterActivity integerActivity = masterActivity(fullVehicleUp, vehicleUpRows);
        boolean integerValid = !fullVehicleUp.isPhaseOneActive()
                && Math.abs(integerObjective - 84.199502484484) <= 1e-6
                && !integerActivity.fractional()
                && Math.abs(integerActivity.fleet() - 4.0) <= TINY_TOL
                && artificialMass(fullVehicleUp.getColumns(),
                    fullVehicleUp.getSolution()) <= TINY_TOL
                && fullVehicleUp.getPositiveBranchArtificialMass() <= TINY_TOL
                && fullVehicleUp.getNumConstraints() == 9
                && sameActiveRowOrder(fullVehicleUp, vehicleUpRows);

        pdp.colgen.ColumnGenerationSolver.CGResult rootCg = configuredTinyCg(instance).solve();
        pdp.colgen.ColumnGenerationSolver downCgSolver = configuredTinyCg(instance);
        downCgSolver.setBranchingRules(downRows.branchingRules);
        pdp.colgen.ColumnGenerationSolver.CGResult downCg = downCgSolver.solve();
        pdp.colgen.ColumnGenerationSolver upCgSolver = configuredTinyCg(instance);
        upCgSolver.setBranchingRules(upRows.branchingRules);
        pdp.colgen.ColumnGenerationSolver.CGResult upCg = upCgSolver.solve();
        pdp.colgen.ColumnGenerationSolver vehicleDownCgSolver = configuredTinyCg(instance);
        vehicleDownCgSolver.setBranchingRules(vehicleDownRows.branchingRules);
        pdp.colgen.ColumnGenerationSolver.CGResult vehicleDownCg = vehicleDownCgSolver.solve();
        pdp.colgen.ColumnGenerationSolver vehicleUpCgSolver = configuredTinyCg(instance);
        vehicleUpCgSolver.setBranchingRules(vehicleUpRows.branchingRules);
        pdp.colgen.ColumnGenerationSolver.CGResult vehicleUpCg = vehicleUpCgSolver.solve();
        boolean cgValid = exactCgMatches(rootCg, rootObjective, 7, emptyRows)
                && infeasibleCgMatches(downCg, 0.5, 0.5, 0.0, 8, downRows)
                && exactCgMatches(upCg, upObjective, 8, upRows)
                && infeasibleCgMatches(vehicleDownCg, 0.25, 0.0, 0.25,
                    9, vehicleDownRows)
                && exactCgMatches(vehicleUpCg, integerObjective, 9, vehicleUpRows);

        List<SubsetRowCut> inheritedSrRows = List.of(
                new SubsetRowCut(1210, Set.of(0, 3, 4), 2),
                new SubsetRowCut(1211, Set.of(0, 3, 5), 2));
        TrackingCutManager treeManager = new TrackingCutManager(instance, true, true);
        for (SubsetRowCut cut : inheritedSrRows) treeManager.addCut(cut);
        ActiveRowFixture inheritedTreeRows = new ActiveRowFixture(
                inheritedSrRows, Collections.emptyList(), Collections.emptyList());
        BranchAndPrice bap = new BranchAndPrice(instance, treeManager, 30, 30.0);
        bap.setPaperInstanceGroup(SolverConfig.PaperInstanceGroup.RC);
        bap.setEnableCuts(true);
        bap.setEnableRobustCuts(true);
        bap.setUseNGRoutes(false);
        BranchAndPrice.BranchAndPriceResult tree = bap.solve();
        String treeAggregateViolation = treePricingAggregateViolation(tree);
        pdp.colgen.ColumnGenerationSolver.PricingAggregate treeAggregate =
                tree.getPricingAggregate();
        List<BranchAndPrice.BranchEvent> events = tree.getBranchEvents();
        boolean traceValid = events.size() == 2
                && events.get(0).type() == BranchingRule.BranchType.SET_OUTFLOW
                && events.get(0).depth() == 0
                && Math.abs(events.get(0).activity() - 2.5) <= TINY_TOL
                && expectedSet.equals(events.get(0).vertexSet())
                && Math.abs(events.get(0).downRhs() - 2.0) <= TINY_TOL
                && Math.abs(events.get(0).upRhs() - 3.0) <= TINY_TOL
                && events.get(1).type() == BranchingRule.BranchType.VEHICLE_COUNT
                && events.get(1).depth() == 1
                && Math.abs(events.get(1).activity() - 3.25) <= TINY_TOL
                && Math.abs(events.get(1).downRhs() - 3.0) <= TINY_TOL
                && Math.abs(events.get(1).upRhs() - 4.0) <= TINY_TOL;
        IncumbentAudit incumbent = auditIncumbent(instance, tree, inheritedTreeRows);
        List<BranchAndPrice.NodeRunStats> nodeRuns = tree.getNodeRuns();
        int maxDepth = nodeRuns.stream().mapToInt(BranchAndPrice.NodeRunStats::depth)
                .max().orElse(-1);
        boolean inheritedRowsAtEveryNode = !nodeRuns.isEmpty()
                && nodeRuns.stream().allMatch(node -> node.activeSrRows() == 2);
        BranchAndPrice.NodeRunStats rootRun = nodeRuns.stream()
                .filter(node -> node.depth() == 0).findFirst().orElse(null);
        BranchAndPrice.NodeRunStats fractionalChildRun = nodeRuns.stream()
                .filter(node -> node.depth() == 1
                        && Math.abs(node.stageAVehicleActivity() - 3.25) <= TINY_TOL)
                .findFirst().orElse(null);
        boolean stageBoundaryValid = rootRun != null
                && rootRun.stageACalls() == 1
                && rootRun.stageBCalls() == 1
                && Math.abs(rootRun.stageAVehicleActivity() - 3.0) <= TINY_TOL
                && fractionalChildRun != null
                && fractionalChildRun.stageACalls() == 1
                && fractionalChildRun.stageBCalls() == 0
                && treeManager.separationOrder.size() >= 3
                && treeManager.separationOrder.subList(0, 3)
                    .equals(List.of("RCI", "2PATH", "SR"));
        boolean depthTwoRowsCertified = nodeRuns.stream()
                .filter(node -> node.depth() >= 2)
                .allMatch(node -> node.activeBranchRows() == 2
                        && Boolean.TRUE.equals(node.finalPricingExhaustive())
                        && "COMPLETE".equals(node.finalPricingTermination()));
        boolean allNodePricingExact = !nodeRuns.isEmpty()
                && nodeRuns.stream().allMatch(node ->
                    ("PROVEN".equals(node.nodeStatus())
                        || "INFEASIBLE".equals(node.nodeStatus()))
                    && Boolean.TRUE.equals(node.finalPricingExhaustive())
                    && "COMPLETE".equals(node.finalPricingTermination()));
        boolean treeValid = tree.getTreeStatus() == BranchAndPrice.TreeStatus.OPTIMAL
                && tree.getExploredNodes() >= 5
                && maxDepth >= 2
                && tree.getOpenNodes() == 0
                && tree.getLimitedNodes() == 0
                && tree.getExactNodes() >= 3
                && tree.getInfeasibleNodes() >= 2
                && Math.abs(tree.getObjectiveValue() - 84.199502484484) <= 1e-6
                && Math.abs(tree.getGlobalLowerBound() - 84.199502484484) <= 1e-5
                && Math.abs(tree.getObjectiveValue() - integerObjective) <= 1e-6
                && Math.abs(tree.getGlobalLowerBound() - integerObjective) <= 1e-5
                && incumbent.valid()
                && Math.abs(incumbent.cost() - integerObjective) <= 1e-6
                && treeManager.getNumCuts() == 2
                && treeManager.getCuts().equals(inheritedSrRows)
                && inheritedRowsAtEveryNode
                && stageBoundaryValid
                && depthTwoRowsCertified
                && allNodePricingExact
                && treeAggregateViolation == null
                && treeAggregate.getLimitedCalls() == 0
                && treeAggregate.getExhaustiveCalls() == treeAggregate.getPricingCalls()
                && treeAggregate.getPhaseOneCalls() > 0
                && treeAggregate.getPhaseTwoCalls() > 0
                && treeAggregate.getGeneratedColumns() + treeAggregate.getDuplicateColumns()
                    == treeAggregate.getRoutesReturned()
                && !treeAggregate.isNgEffective()
                && treeAggregate.isCutsEnabled()
                && treeAggregate.getActiveSrRows() == 2
                && treeAggregate.getActiveRobustRows() == 0;

        fullRoot.dispose();
        fullDown.dispose();
        fullUp.dispose();
        fullVehicleDown.dispose();
        fullVehicleUp.dispose();

        int failures = 0;
        if (!rootValid || !downValid || !upValid
                || !vehicleDownValid || !integerValid) {
            System.out.printf("[FAIL] SET_OUTFLOW full-master fixture: routes=%d root=%.9f "
                            + "fleet=%.9f outflow=%.9f down=%.9f up=%.9f/%.9f "
                            + "vehicleDown=%.9f integer=%.9f%n",
                    routes.size(), rootObjective, rootActivity.fleet(), rootOutflow,
                    downObjective, upObjective, upActivity.fleet(),
                    vehicleDownObjective, integerObjective);
            failures++;
        }
        if (!cgValid) {
            System.out.printf("[FAIL] SET_OUTFLOW child CG certificate: root=%s/%.9f "
                            + "down=%s/%.9f up=%s/%.9f vehicleDown=%s/%.9f "
                            + "integer=%s/%.9f%n",
                    rootCg.getStatus(), rootCg.getObjectiveValue(),
                    downCg.getStatus(), downCg.getObjectiveValue(),
                    upCg.getStatus(), upCg.getObjectiveValue(),
                    vehicleDownCg.getStatus(), vehicleDownCg.getObjectiveValue(),
                    vehicleUpCg.getStatus(), vehicleUpCg.getObjectiveValue());
            failures++;
        }
        if (!traceValid || !treeValid) {
            System.out.printf("[FAIL] SET_OUTFLOW active-SR depth-two tree: trace=%b events=%s status=%s "
                            + "explored=%d exact=%d limited=%d infeasible=%d "
                            + "objective=%.9f globalLB=%.9f incumbent=%b/%.9f "
                            + "depth=%d rows=%s inherited=%b depthTwo=%b exactPricing=%b%n",
                    traceValid, events, tree.getTreeStatus(), tree.getExploredNodes(),
                    tree.getExactNodes(), tree.getLimitedNodes(), tree.getInfeasibleNodes(),
                    tree.getObjectiveValue(), tree.getGlobalLowerBound(),
                    incumbent.valid(), incumbent.cost(), maxDepth,
                    nodeRuns.stream().map(node -> node.depth() + ":"
                            + node.activeSrRows() + "/" + node.activeBranchRows()).toList(),
                    inheritedRowsAtEveryNode, depthTwoRowsCertified, allNodePricingExact);
            if (treeAggregateViolation != null) {
                System.out.printf("[FAIL] SET_OUTFLOW tree aggregate: %s%n",
                        treeAggregateViolation);
            }
            failures++;
        }
        if (failures == 0) {
            System.out.printf("[OK] SET_OUTFLOW active-SR depth-two tree: routes=%d root=%.9f "
                            + "fleet=%.2f outflow=%.2f up=%.9f/fleet=%.2f "
                            + "integer=%.9f nodes=%d depth=%d SR=%d exact=%d infeasible=%d events=%s%n",
                    routes.size(), rootObjective, rootActivity.fleet(), rootOutflow,
                    upObjective, upActivity.fleet(), integerObjective,
                    tree.getExploredNodes(), maxDepth, treeAggregate.getActiveSrRows(),
                    tree.getExactNodes(),
                    tree.getInfeasibleNodes(), events);
        }
        return failures;
    }

    private static boolean exactCgMatches(
            pdp.colgen.ColumnGenerationSolver.CGResult result, double objective,
            int constraints, ActiveRowFixture rows) {
        return result.getStatus() == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                && result.isLowerBoundProven()
                && result.hasCurrentRmpSolution()
                && result.getLastPricingResult() != null
                && result.getLastPricingResult().isExhaustive()
                && Math.abs(result.getObjectiveValue() - objective) <= 1e-6
                && result.getPositiveArtificialMass() <= TINY_TOL
                && result.getPositiveRobustArtificialMass() <= TINY_TOL
                && result.getPositiveBranchArtificialMass() <= TINY_TOL
                && result.getNumConstraints() == constraints
                && sameActiveRowOrder(result, rows)
                && pricingAggregateViolation(result) == null;
    }

    private static boolean infeasibleCgMatches(
            pdp.colgen.ColumnGenerationSolver.CGResult result, double objective,
            double baseArtificial, double branchArtificial,
            int constraints, ActiveRowFixture rows) {
        return result.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.RMP_INFEASIBLE
                && result.isInfeasibilityProven()
                && result.getInfeasibilityProof()
                    == pdp.colgen.ColumnGenerationSolver.InfeasibilityProof.EXHAUSTIVE_PHASE_ONE
                && result.hasCurrentRmpSolution()
                && result.getLastPricingResult() != null
                && result.getLastPricingResult().isExhaustive()
                && Math.abs(result.getObjectiveValue() - objective) <= TINY_TOL
                && Math.abs(result.getPositiveArtificialMass() - baseArtificial) <= TINY_TOL
                && result.getPositiveRobustArtificialMass() <= TINY_TOL
                && Math.abs(result.getPositiveBranchArtificialMass()
                    - branchArtificial) <= TINY_TOL
                && !result.isLowerBoundProven()
                && result.getNumConstraints() == constraints
                && sameActiveRowOrder(result, rows)
                && pricingAggregateViolation(result) == null;
    }

    private static double setOutflowActivity(List<Column> columns, double[] solution,
                                             BitSet set, PDPTWInstance instance) {
        double activity = 0.0;
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            if (solution[k] <= TINY_TOL || columns.get(k).isArtificial()) continue;
            int[] route = columns.get(k).getNodeSequence();
            for (int i = 1; i < route.length; i++) {
                if (set.get(route[i - 1]) && !set.get(route[i])) {
                    activity += solution[k];
                }
            }
        }
        return activity;
    }

    private static double subsetRowActivity(List<Column> columns, double[] solution,
                                            SubsetRowCut cut) {
        double activity = 0.0;
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            if (solution[k] <= TINY_TOL || columns.get(k).isArtificial()) continue;
            activity += solution[k] * cut.getCoefficientForServedRequests(
                    columns.get(k).getServedRequests());
        }
        return activity;
    }

    private static boolean isFixtureTriangleCut(SubsetRowCut cut) {
        return cut != null && cut.getL() == 2
                && isFixtureTriangleSubset(cut.getSubsetRequests());
    }

    private static boolean isFixtureTriangleSubset(Set<Integer> subset) {
        return Set.of(0, 1, 2).equals(subset);
    }

    private static int checkIntegerIncumbentValidationContract() {
        PDPTWInstance instance = buildWideThreeRequestInstance();
        BranchAndPrice bap = new BranchAndPrice(instance, null, 30, 30.0);
        int[] route01 = routeForRequests(instance, 0, 1);
        int[] route2 = routeForRequests(instance, 2);
        double cost01 = routeCost(instance, route01);
        double cost2 = routeCost(instance, route2);
        Column col01 = new Column(100, route01, cost01, 0.0, instance);
        Column col2 = new Column(101, route2, cost2, 0.0, instance);
        List<Column> legalColumns = Arrays.asList(col01, col2);
        double legalObjective = cost01 + cost2;
        int failures = 0;

        failures += expectIncumbentValidation(bap, instance, legalColumns,
                new double[]{1.0, 1.0}, legalObjective, List.of(), true, "legal incumbent");
        failures += expectIncumbentValidation(bap, instance, legalColumns,
                new double[]{1.1, 1.0}, legalObjective, List.of(), false, "theta above one");
        BranchAndPrice.IntegerIncumbentValidation thetaTwo = validateIncumbent(
                bap, instance, legalColumns, new double[]{2.0, 0.0}, cost01,
                List.of());
        if (thetaTwo.valid() || !thetaTwo.thetaIntegral()) {
            System.out.println("[FAIL] incumbent validator: theta=2 must be rejected as integral-looking");
            failures++;
        }
        failures += expectIncumbentValidation(bap, instance, legalColumns,
                new double[]{-0.1, 1.0}, legalObjective, List.of(), false, "negative theta");
        failures += expectIncumbentValidation(bap, instance, legalColumns,
                new double[]{Double.NaN, 1.0}, legalObjective, List.of(), false, "NaN theta");

        Column artificial = new Column(102, 0, 1000.0, instance);
        failures += expectIncumbentValidation(bap, instance,
                Arrays.asList(artificial, col2), new double[]{1.0, 1.0},
                1000.0 + cost2, List.of(), false, "artificial selected");
        failures += expectIncumbentValidation(bap, instance,
                List.of(col01), new double[]{1.0}, cost01,
                List.of(), false, "missing request coverage");

        Column duplicate01 = new Column(103, route01, cost01, 0.0, instance);
        failures += expectIncumbentValidation(bap, instance,
                Arrays.asList(col01, duplicate01, col2),
                new double[]{1.0, 1.0, 1.0}, legalObjective * 2.0,
                List.of(), false, "duplicate request coverage");

        Column emptyRoute = new Column(104,
                new int[]{instance.getStartDepotIndex(), instance.getEndDepotIndex()},
                routeCost(instance, new int[]{instance.getStartDepotIndex(), instance.getEndDepotIndex()}),
                0.0, instance);
        failures += expectIncumbentValidation(bap, instance,
                Arrays.asList(col01, col2, emptyRoute, new Column(105,
                        new int[]{instance.getStartDepotIndex(), instance.getEndDepotIndex()},
                        0.0, 0.0, instance)),
                new double[]{1.0, 1.0, 1.0, 1.0}, legalObjective,
                List.of(), false, "fleet exceeded");

        int[] infeasibleRoute = {
                instance.getStartDepotIndex(), instance.getDeliveryIndex(0),
                instance.getPickupIndex(0), instance.getEndDepotIndex()};
        Column infeasibleColumn = new Column(106, infeasibleRoute,
                routeCost(instance, infeasibleRoute), 0.0, instance);
        failures += expectIncumbentValidation(bap, instance,
                List.of(infeasibleColumn, col2), new double[]{1.0, 1.0},
                routeCost(instance, infeasibleRoute) + cost2,
                List.of(), false, "infeasible route");

        BitSet requestZeroVertices = bitSet(instance.getPickupIndex(0), instance.getDeliveryIndex(0));
        BranchingRule violatedBranch = BranchingRule.createSetOutflowUp(
                900, requestZeroVertices, 1.1, 1, null);
        failures += expectIncumbentValidation(bap, instance, legalColumns,
                new double[]{1.0, 1.0}, legalObjective,
                List.of(violatedBranch), false, "branch row violation");
        failures += expectIncumbentValidation(bap, instance, legalColumns,
                new double[]{1.0, 1.0}, legalObjective + 1.0,
                List.of(), false, "objective mismatch");

        if (failures == 0) {
            System.out.println("[OK] incumbent validation contract: binary theta, route, coverage, "
                    + "fleet, branch rows and objective audit");
        }
        return failures;
    }

    private static int expectIncumbentValidation(BranchAndPrice bap, PDPTWInstance instance,
                                                   List<Column> columns, double[] theta,
                                                   double objective, List<BranchingRule> rules,
                                                   boolean expectedValid, String label) {
        BranchAndPrice.IntegerIncumbentValidation validation = validateIncumbent(
                bap, instance, columns, theta, objective, rules);
        if (validation.valid() != expectedValid) {
            System.out.printf("[FAIL] incumbent validator: %s -> valid=%b reason=%s%n",
                    label, validation.valid(), validation.reason());
            return 1;
        }
        return 0;
    }

    private static BranchAndPrice.IntegerIncumbentValidation validateIncumbent(
            BranchAndPrice bap, PDPTWInstance instance, List<Column> columns,
            double[] theta, double objective, List<BranchingRule> rules) {
        BranchNode node = new BranchNode(0, 0, null);
        node.setColumns(columns);
        node.setSolution(theta);
        node.setLpObjective(objective);
        for (BranchingRule rule : rules) node.addBranchingRule(rule);
        return bap.validateIntegerIncumbent(node);
    }

    private static double routeCost(PDPTWInstance instance, int[] route) {
        double cost = 0.0;
        for (int i = 1; i < route.length; i++) {
            cost += instance.getTravelTime(route[i - 1], route[i]);
        }
        return cost;
    }

    private static int checkSubsetRowCutContract() {
        Set<Integer> subset = Set.of(0, 1, 2);
        SubsetRowCut cut = new SubsetRowCut(0, subset, 2);
        List<String> violations = new ArrayList<>();

        for (int mask = 0; mask < 8; mask++) {
            Set<Integer> served = new HashSet<>();
            for (int r = 0; r < 3; r++) {
                if ((mask & (1 << r)) != 0) served.add(r);
            }
            int expected = Integer.bitCount(mask) / 2;
            if (cut.getCoefficient(served) != expected
                    || cut.getCoefficientForServedRequests(served) != expected
                    || cut.coefficientForRelevantVisits(Integer.bitCount(mask)) != expected) {
                violations.add("served mask " + mask);
            }
        }

        cut.setSigma(-3.0);
        if (Math.abs(cut.getReducedCostContribution(Set.of(0, 1)) - 3.0) > TINY_TOL
                || Math.abs(cut.transitionAdjustment(0, 1)) > TINY_TOL
                || Math.abs(cut.transitionAdjustment(1, 2) - 3.0) > TINY_TOL
                || Math.abs(cut.transitionAdjustment(2, 3)) > TINY_TOL) {
            violations.add("dual sign or transition parity");
        }

        for (int forwardVisits = 0; forwardVisits <= 3; forwardVisits++) {
            for (int backwardVisits = 0; backwardVisits <= 3; backwardVisits++) {
                for (int openMask = 0; openMask < 8; openMask++) {
                    int openCount = Integer.bitCount(openMask);
                    int directVisits = forwardVisits + backwardVisits - openCount;
                    if (directVisits < 0) continue;
                    BitSet open = BitSet.valueOf(new long[]{openMask});
                    double partial = -cut.getSigma()
                            * (forwardVisits / 2 + backwardVisits / 2);
                    double corrected = partial + cut.mergeCorrection(
                            open, new BitSet(), forwardVisits, backwardVisits);
                    double expected = -cut.getSigma() * (directVisits / 2);
                    if (Math.abs(corrected - expected) > TINY_TOL) {
                        violations.add("merge parity f=" + forwardVisits
                                + " b=" + backwardVisits + " open=" + openMask);
                    }
                }
            }
        }

        if (!checkSubsetRowMergeCase(cut, bitSet(0, 1), bitSet(0, 1), 2, 2)
                || !checkSubsetRowMergeCase(cut, bitSet(0, 1), bitSet(1), 2, 1)
                || !checkSubsetRowMergeCase(cut, bitSet(1), bitSet(0, 1), 1, 2)) {
            violations.add("two-sided merge open correction");
        }

        PDPTWInstance instance = buildTightFourRequestInstance();
        int[] allRequests = new int[2 + 2 * instance.getNumRequests()];
        int p = 0;
        allRequests[p++] = instance.getStartDepotIndex();
        for (int r = 0; r < instance.getNumRequests(); r++) {
            allRequests[p++] = instance.getPickupIndex(r);
            allRequests[p++] = instance.getDeliveryIndex(r);
        }
        allRequests[p] = instance.getEndDepotIndex();
        List<Column> columns = Arrays.asList(
                new Column(0, allRequests, 0.0, 0.0, instance),
                new Column(1, allRequests, 0.0, 0.0, instance));
        CutManager manager = new CutManager(instance, 3, 1e-9, 2);
        List<SubsetRowCut> separated = manager.separateCuts(columns,
                new double[]{0.6, 0.6});
        List<Set<Integer>> expectedOrder = Arrays.asList(
                Set.of(0, 1, 2), Set.of(0, 1, 3));
        if (separated.size() != 2 || manager.getNumCuts() != 2
                || manager.getMaxCuts() != 2
                || !separated.get(0).getSubsetRequests().equals(expectedOrder.get(0))
                || !separated.get(1).getSubsetRequests().equals(expectedOrder.get(1))
                || separated.stream().anyMatch(sr -> sr.getL() != 2
                    || sr.getSubsetRequests().size() != 3)
                || !manager.separateCuts(columns, new double[]{0.6, 0.6}).isEmpty()
                || manager.getNumCuts() != 2) {
            violations.add("paper triple separation, lexicographic order, or cap");
        }

        CutManager duplicateManager = new CutManager(instance, 3, 1e-9, 5);
        List<SubsetRowCut> firstRound = duplicateManager.separateCuts(columns,
                new double[]{0.6, 0.6});
        List<SubsetRowCut> duplicateRound = duplicateManager.separateCuts(columns,
                new double[]{0.6, 0.6});
        if (firstRound.size() != 4 || duplicateRound.size() != 0
                || duplicateManager.getNumCuts() != 4) {
            violations.add("duplicate separation must not grow the manager");
        }

        CutManager nonViolatingManager = new CutManager(instance, 3, 1e-9, 5);
        if (!nonViolatingManager.separateCuts(columns, new double[]{0.4, 0.4}).isEmpty()
                || nonViolatingManager.getNumCuts() != 0) {
            violations.add("non-violated separation");
        }

        List<Column> rankingColumns = Arrays.asList(
                new Column(10, routeForRequests(instance, 0, 1), 0.0, 0.0, instance),
                new Column(11, routeForRequests(instance, 0, 2), 0.0, 0.0, instance),
                new Column(12, routeForRequests(instance, 1, 2), 0.0, 0.0, instance),
                new Column(13, routeForRequests(instance, 0, 3), 0.0, 0.0, instance),
                new Column(14, routeForRequests(instance, 1, 3), 0.0, 0.0, instance),
                new Column(15, routeForRequests(instance, 2, 3), 0.0, 0.0, instance));
        CutManager rankingManager = new CutManager(instance, 3, 1e-9, 1);
        List<SubsetRowCut> ranked = rankingManager.separateCuts(rankingColumns,
                new double[]{1.5, 0.3, 0.3, 0.01, 0.01, 0.01});
        if (ranked.size() != 1
                || !ranked.get(0).getSubsetRequests().equals(Set.of(0, 1, 2))) {
            violations.add("violation descending order or cap selection");
        }

        CutManager defaultManager = new CutManager(instance);
        if (defaultManager.getMaxCuts() != CutManager.DEFAULT_MAX_CUTS
                || defaultManager.getMaxCuts() != 60) {
            violations.add("default SR cap must be 60");
        }

        PDPTWInstance scaleInstance = buildSrScaleInstance(41);
        List<Column> scaleColumns = new ArrayList<>();
        List<Double> scaleValues = new ArrayList<>();
        scaleColumns.add(new Column(200, routeForRequests(scaleInstance, 0, 1),
                0.0, 0.0, scaleInstance));
        scaleValues.add(0.4);
        scaleColumns.add(new Column(201, routeForRequests(scaleInstance, 0, 2),
                0.0, 0.0, scaleInstance));
        scaleValues.add(0.4);
        scaleColumns.add(new Column(202, routeForRequests(scaleInstance, 0, 1, 2),
                0.0, 0.0, scaleInstance));
        scaleValues.add(0.3);
        for (int r = 3; r < scaleInstance.getNumRequests(); r++) {
            scaleColumns.add(new Column(203 + r, r, 1.0, scaleInstance));
            scaleValues.add(1.0);
        }
        double[] scaleSolution = scaleValues.stream().mapToDouble(Double::doubleValue).toArray();
        SubsetRowCut scaleTarget = new SubsetRowCut(200, Set.of(0, 1, 2), 2);
        double directScaleLhs = 0.0;
        for (int k = 0; k < scaleColumns.size(); k++) {
            directScaleLhs += scaleSolution[k]
                    * scaleTarget.getCoefficient(scaleColumns.get(k).getServedRequests());
        }
        CutManager scaleManager = new CutManager(scaleInstance, 3, 1e-9, 3);
        List<SubsetRowCut> scaleSeparated = scaleManager.separateCuts(
                scaleColumns, scaleSolution);
        if (Math.abs(directScaleLhs - 1.1) > TINY_TOL
                || scaleSeparated.size() != 1
                || !scaleSeparated.get(0).getSubsetRequests().equals(Set.of(0, 1, 2))
                || !scaleManager.separateCuts(scaleColumns, scaleSolution).isEmpty()
                || scaleManager.getNumCuts() != 1) {
            violations.add("41-request exact separation or duplicate suppression");
        }

        CutManager addManager = new CutManager(instance, 3, 1e-9, 2);
        addManager.addCut(new SubsetRowCut(100, Set.of(0, 1, 2), 2));
        addManager.addCut(new SubsetRowCut(101, Set.of(0, 1, 2), 2));
        int afterDuplicate = addManager.getNumCuts();
        addManager.addCut(new SubsetRowCut(102, Set.of(0, 1, 3), 2));
        addManager.addCut(new SubsetRowCut(103, Set.of(0, 2, 3), 2));
        boolean pairRejected = false;
        boolean wrongLRejected = false;
        try {
            addManager.addCut(new SubsetRowCut(104, Set.of(0, 1), 2));
        } catch (IllegalArgumentException expected) {
            pairRejected = true;
        }
        try {
            addManager.addCut(new SubsetRowCut(105, Set.of(0, 1, 2), 3));
        } catch (IllegalArgumentException expected) {
            wrongLRejected = true;
        }
        if (afterDuplicate != 1 || addManager.getNumCuts() != 2
                || !pairRejected || !wrongLRejected) {
            violations.add("addCut validation, duplicate, or cap");
        }

        if (violations.isEmpty()) {
            System.out.println("[OK] SR cut contract: triples, masks, dual sign, merge parity, "
                    + "separation, order, duplicate and cap");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] SR cut contract: " + violation);
        }
        return violations.size();
    }

    private static int checkRobustRowContract() {
        PDPTWInstance instance = buildWideThreeRequestInstance();
        List<String> violations = new ArrayList<>();
        int start = instance.getStartDepotIndex();
        int end = instance.getEndDepotIndex();

        Map<Long, Double> masterArcs = new LinkedHashMap<>();
        masterArcs.put(CutManager.RobustRow.arcKey(start, end), 1.0);
        CutManager.RobustRow masterRow = new CutManager.RobustRow(
                0, "TEST-GE", masterArcs, 1.0);
        if (Math.abs(masterRow.getRouteCoefficient(new int[]{start, end}) - 1.0) > TINY_TOL
                || Math.abs(masterRow.getRouteCoefficient(new int[]{end, start})) > TINY_TOL) {
            violations.add("directed route coefficient");
        }
        CutManager.RobustRow otherFamily = new CutManager.RobustRow(
                99, "OTHER-FAMILY", masterArcs, 1.0);
        CutManager.RobustRow uncertifiedRow = new CutManager.RobustRow(
                100, "MASTER-ONLY", CutManager.RobustRow.Sense.GE,
                Collections.singletonMap(
                        CutManager.RobustRow.arcKey(end, start), 1.0),
                1.0, CutManager.RobustRow.PricingDualCapability.NOT_CERTIFIED);
        CutManager.RobustRow certifiedOtherFamily =
                CutManager.RobustRow.certifiedArcAdditive(
                        101, "AUDITED-OTHER-FAMILY", CutManager.RobustRow.Sense.GE,
                        Collections.singletonMap(
                                CutManager.RobustRow.arcKey(end, start), 2.0), 1.0);
        if (!masterRow.supportsPricingDual()
                || !otherFamily.supportsPricingDual()
                || masterRow.isValidityCertified()
                || otherFamily.isValidityCertified()
                || uncertifiedRow.supportsPricingDual()
                || !certifiedOtherFamily.supportsExactPricingCertificate()) {
            violations.add("row validity and pricing-dual capability gates");
        }
        masterRow.setOmega(2.5);
        if (Math.abs(masterRow.getReducedCostContribution(new int[]{start, end}) + 2.5)
                > TINY_TOL) {
            violations.add("GE dual reduced-cost sign");
        }

        CutManager manager = new CutManager(instance);
        manager.addRobustRow(masterRow);
        manager.addRobustRow(otherFamily);
        if (manager.getNumRobustRows() != 1
                || Math.abs(manager.getRobustContribution(new int[]{start, end}) + 2.5)
                    > TINY_TOL) {
            violations.add("manager duplicate or route contribution");
        }

        CutManager certifiedFirst = new CutManager(instance);
        certifiedFirst.addRobustRow(CutManager.RobustRow.certifiedArcAdditive(
                102, "CERTIFIED-FIRST", CutManager.RobustRow.Sense.GE,
                masterArcs, 1.0));
        certifiedFirst.addRobustRow(new CutManager.RobustRow(
                103, "UNVALIDATED-SECOND", CutManager.RobustRow.Sense.GE,
                masterArcs, 1.0));
        CutManager unvalidatedFirst = new CutManager(instance);
        unvalidatedFirst.addRobustRow(new CutManager.RobustRow(
                104, "UNVALIDATED-FIRST", CutManager.RobustRow.Sense.GE,
                masterArcs, 1.0));
        unvalidatedFirst.addRobustRow(CutManager.RobustRow.certifiedArcAdditive(
                105, "CERTIFIED-SECOND", CutManager.RobustRow.Sense.GE,
                masterArcs, 1.0));
        if (certifiedFirst.getNumRobustRows() != 1
                || unvalidatedFirst.getNumRobustRows() != 1
                || certifiedFirst.getRobustRows().get(0).isValidityCertified()
                || unvalidatedFirst.getRobustRows().get(0).isValidityCertified()) {
            violations.add("equivalent-row conservative certification merge");
        }

        MasterProblem phaseOneMaster = new MasterProblem(instance);
        for (int r = 0; r < instance.getNumRequests(); r++) {
            phaseOneMaster.addColumn(new Column(r, r, 100.0, instance));
        }
        phaseOneMaster.addRobustRow(masterRow);
        double phaseOneObjective = phaseOneMaster.solve();
        if (!Double.isFinite(phaseOneObjective)
                || phaseOneMaster.getSolution().length != instance.getNumRequests()
                || phaseOneMaster.getPositiveRobustArtificialCount() != 1
                || Math.abs(phaseOneMaster.getPositiveRobustArtificialMass() - 1.0)
                    > TINY_TOL) {
            violations.add("robust-row Phase-I feasibility");
        }
        phaseOneMaster.addColumn(new Column(
                instance.getNumRequests(), new int[]{start, end}, 7.0, 0.0, instance));
        double restoredObjective = phaseOneMaster.solve();
        if (!Double.isFinite(restoredObjective)
                || phaseOneMaster.getPositiveRobustArtificialCount() != 0
                || phaseOneMaster.getPositiveRobustArtificialMass() > TINY_TOL) {
            violations.add("robust-row Phase-I elimination");
        }

        MasterProblem master = new MasterProblem(instance);
        master.addColumn(new Column(0, new int[]{start, end}, 7.0, 0.0, instance));
        for (int r = 0; r < instance.getNumRequests(); r++) {
            master.addColumn(new Column(1 + r, r, 100.0, instance));
        }
        master.addRobustRow(masterRow);
        Map<Long, Double> reverseArcs = new LinkedHashMap<>();
        reverseArcs.put(CutManager.RobustRow.arcKey(end, start), 1.0);
        CutManager.RobustRow leRow = new CutManager.RobustRow(
                2, "TEST-LE", CutManager.RobustRow.Sense.LE, reverseArcs, 0.0);
        master.addRobustRow(leRow);
        master.addCut(new SubsetRowCut(10, Set.of(0, 1, 2), 2));
        double objective = master.solve();
        double[] robustDuals = master.getRobustDuals();
        double[] cutDuals = master.getCutDuals();
        if (!Double.isFinite(objective) || !master.isSolutionCurrent()
                || master.getNumConstraints() != instance.getNumRequests() + 4
                || robustDuals.length != 2 || robustDuals[0] < -TINY_TOL
                || robustDuals[1] > TINY_TOL
                || Math.abs(masterRow.getOmega() - robustDuals[0]) > TINY_TOL
                || Math.abs(leRow.getOmega() - robustDuals[1]) > TINY_TOL
                || cutDuals.length != 1 || cutDuals[0] > TINY_TOL
                || master.getPositiveRobustArtificialMass() > TINY_TOL) {
            violations.add("master row order, dual sign, or propagation");
        }

        int[] targetRoute = routeForRequests(instance, 0, 1);
        Map<Long, Double> pricingArcs = new LinkedHashMap<>();
        for (int i = 1; i < targetRoute.length; i++) {
            pricingArcs.put(CutManager.RobustRow.arcKey(
                    targetRoute[i - 1], targetRoute[i]), 20.0);
        }
        CutManager.RobustRow pricingRow = new CutManager.RobustRow(
                1, "TEST-PRICING", pricingArcs, 0.0);
        pricingRow.setOmega(1.0);

        ResourceExtensionFunction ref = new ResourceExtensionFunction(instance, null);
        ref.setDuals(new double[instance.getNumRequests()], 0.0);
        ref.setRobustRows(Collections.singletonList(pricingRow));
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> allRoutes = oracle.enumerateAllRoutes();
        if (ref.countForwardDtiViolations(TINY_TOL) != 0
                || ref.countBackwardPtiViolations(TINY_TOL) != 0) {
            violations.add("DTI/PTI repair");
        }
        for (TinyRoute route : allRoutes) {
            if (Math.abs(ref.repairedRouteDelta(route.nodes, true)) > TINY_TOL
                    || Math.abs(ref.repairedRouteDelta(route.nodes, false)) > TINY_TOL) {
                violations.add("repair changed complete route cost");
                break;
            }
        }

        double expectedMin = Double.POSITIVE_INFINITY;
        for (TinyRoute route : allRoutes) {
            expectedMin = Math.min(expectedMin,
                    route.cost + pricingRow.getReducedCostContribution(route.nodes));
        }
        if (expectedMin >= -BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE) {
            violations.add("test robust row did not create a negative route");
        } else {
            for (BidirectionalLabelingSolver.PricingStrategy strategy : TINY_PRICING_STRATEGIES) {
                BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, null);
                pricing.setCuts(Collections.emptyList());
                pricing.setRobustRows(Collections.singletonList(pricingRow));
                pricing.setBranchingRules(Collections.emptyList());
                pricing.setDualPrices(new double[instance.getNumRequests()], 0.0);
                pricing.setPricingStrategy(strategy);
                int auditBefore = BidirectionalLabelingSolver.auditMismatchCount;
                BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
                double actualMin = Double.POSITIVE_INFINITY;
                for (BidirectionalLabelingSolver.PricingRoute route : result.getRoutes()) {
                    actualMin = Math.min(actualMin, route.reducedCost);
                    TinyRoute direct = oracle.evaluateRoute(route.nodes);
                    double directRc = direct == null ? Double.NaN
                            : direct.cost + pricingRow.getReducedCostContribution(route.nodes);
                    if (direct == null || Math.abs(route.reducedCost - directRc) > TINY_TOL) {
                        violations.add(strategy + " direct robust RC audit");
                        break;
                    }
                }
                if (!result.isExhaustive() || Math.abs(actualMin - expectedMin) > TINY_TOL
                        || BidirectionalLabelingSolver.auditMismatchCount != auditBefore) {
                    violations.add(strategy + " robust pricing oracle");
                }
            }
        }

        if (violations.isEmpty()) {
            System.out.println("[OK] robust row contract: directed coefficient, GE/LE dual, "
                    + "Phase-I, master offsets, DTI/PTI repair, merge and exhaustive pricing");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] robust row contract: " + violation);
        }
        return violations.size();
    }

    private static int checkRobustSeparationContract() {
        PDPTWInstance instance = buildTightFourRequestInstance();
        List<String> violations = new ArrayList<>();

        BitSet roundedSet = bitSet(instance.getDeliveryIndex(0),
                instance.getDeliveryIndex(1));
        CutManager rciManager = new CutManager(instance);
        if (rciManager.getRoundedCapacityRhs(roundedSet) != 2
                || Math.abs(rciManager.getCutSetArcCoefficients(roundedSet)
                    .getOrDefault(CutManager.RobustRow.arcKey(
                            instance.getDeliveryIndex(0), instance.getEndDepotIndex()), 0.0)
                    - 1.0) > TINY_TOL
                || Math.abs(rciManager.getCutSetArcCoefficients(roundedSet)
                    .getOrDefault(CutManager.RobustRow.arcKey(
                            instance.getPickupIndex(0), instance.getDeliveryIndex(0)), 0.0))
                    > TINY_TOL) {
            violations.add("RCI kappa or directed delta+(S) coefficient");
        }

        PDPTWInstance twoPathInstance = buildTwoPathInfeasibleInstance();
        List<Column> columns = Arrays.asList(
                new Column(0, routeForRequests(twoPathInstance, 0), 0.0, 0.0,
                        twoPathInstance),
                new Column(1, routeForRequests(twoPathInstance, 1), 0.0, 0.0,
                        twoPathInstance));
        double[] solution = {0.5, 0.5};
        BitSet twoPathSet = bitSet(twoPathInstance.getPickupIndex(0),
                twoPathInstance.getDeliveryIndex(0), twoPathInstance.getPickupIndex(1),
                twoPathInstance.getDeliveryIndex(1));
        Map<String, String> oldTwoPath = new LinkedHashMap<>();
        CutManager.TwoPathFeasibility ordered;
        List<CutManager.RobustRow> first;
        List<CutManager.RobustRow> duplicate;
        int robustRowsAfterDuplicate = -1;
        boolean exactTwoPathRow = false;
        boolean randomizedReplay = false;
        boolean differentSeedTrace = false;
        boolean feasibilityCache = false;
        boolean duplicateRowsFiltered = false;
        boolean deterministicFallback = false;
        boolean limitedFailClosed = false;
        boolean strictFlowStop = false;
        try {
            setProperty(oldTwoPath, "pdp.cuts.twoPath.randomSeed", "2009");
            setProperty(oldTwoPath, "pdp.cuts.twoPath.trialsPerStart", "5");
            setProperty(oldTwoPath, "pdp.cuts.twoPath.noiseMax", "0.3");
            setProperty(oldTwoPath, "pdp.cuts.twoPath.maxStates", "500000");

            CutManager manager = new CutManager(twoPathInstance);
            ordered = manager.checkTwoPathOrderedFeasibility(twoPathSet);
            first = manager.separateTwoPathCuts(columns, solution);
            CutManager.TwoPathSeparationStats firstStats =
                    manager.getLastTwoPathSeparationStats();
            duplicate = manager.separateTwoPathCuts(columns, solution);
            robustRowsAfterDuplicate = manager.getNumRobustRows();
            duplicateRowsFiltered = robustRowsAfterDuplicate
                        == first.size() + duplicate.size()
                    && new HashSet<>(manager.getRobustRows()).size()
                        == robustRowsAfterDuplicate;
            CutManager.TwoPathSeparationStats duplicateStats =
                    manager.getLastTwoPathSeparationStats();
            Map<Long, Double> expectedArcs =
                    manager.getCutSetArcCoefficients(twoPathSet);

            CutManager replayManager = new CutManager(twoPathInstance);
            List<CutManager.RobustRow> replay =
                    replayManager.separateTwoPathCuts(columns, solution);
            CutManager.TwoPathSeparationStats replayStats =
                    replayManager.getLastTwoPathSeparationStats();
            randomizedReplay = first.equals(replay)
                    && firstStats.growthTraceHash() == replayStats.growthTraceHash()
                    && firstStats.growthTraceHash() == 0xE025F963C0F443B9L
                    && firstStats.randomSeed() == 2009L
                    && firstStats.trialsPerStart() == 5
                    && Math.abs(firstStats.noiseMax() - 0.3) <= TINY_TOL
                    && firstStats.maxStates() == 500000
                    && firstStats.trials() == (twoPathInstance.getNumNodes() - 2) * 5;

            System.setProperty("pdp.cuts.twoPath.randomSeed", "2010");
            CutManager otherSeedManager = new CutManager(twoPathInstance);
            otherSeedManager.separateTwoPathCuts(columns, solution);
            differentSeedTrace = firstStats.growthTraceHash()
                    != otherSeedManager.getLastTwoPathSeparationStats().growthTraceHash();

            feasibilityCache = firstStats.exactChecks() > 0
                    && manager.getTwoPathFeasibilityCacheSize() > 0
                    && duplicateStats.cacheHits() > 0
                    && duplicateStats.exactChecks() < firstStats.exactChecks();

            System.setProperty("pdp.cuts.twoPath.randomSeed", "2009");
            System.setProperty("pdp.cuts.twoPath.trialsPerStart", "1");
            System.setProperty("pdp.cuts.twoPath.noiseMax", "0.0");
            CutManager deterministicManager = new CutManager(twoPathInstance);
            List<CutManager.RobustRow> deterministicRows =
                    deterministicManager.separateTwoPathCuts(columns, solution);
            deterministicFallback = deterministicRows.size() == 3
                    && deterministicManager.getLastTwoPathSeparationStats()
                        .growthTraceHash() == 0x01BEBADC46FFABD5L
                    && deterministicRows.stream().anyMatch(row ->
                        row.getArcCoefficients().equals(expectedArcs));

            System.setProperty("pdp.cuts.twoPath.trialsPerStart", "1");
            System.setProperty("pdp.cuts.twoPath.noiseMax", "0.0");
            System.setProperty("pdp.cuts.twoPath.maxStates", "1");
            CutManager limitedManager = new CutManager(twoPathInstance);
            List<CutManager.RobustRow> limited =
                    limitedManager.separateTwoPathCuts(columns, solution);
            CutManager.TwoPathSeparationStats limitedFirst =
                    limitedManager.getLastTwoPathSeparationStats();
            List<CutManager.RobustRow> limitedAgain =
                    limitedManager.separateTwoPathCuts(columns, solution);
            CutManager.TwoPathSeparationStats limitedSecond =
                    limitedManager.getLastTwoPathSeparationStats();
            limitedFailClosed = limited.isEmpty()
                    && limitedAgain.isEmpty()
                    && limitedFirst.incompleteChecks() > 0
                    && limitedFirst.exactChecks() > 0
                    && limitedSecond.exactChecks() == 0
                    && limitedSecond.cacheHits() > 0;

            System.setProperty("pdp.cuts.twoPath.trialsPerStart", "1");
            System.setProperty("pdp.cuts.twoPath.noiseMax", "0.0");
            System.setProperty("pdp.cuts.twoPath.maxStates", "500000");
            CutManager flowThreeManager = new CutManager(twoPathInstance);
            flowThreeManager.separateTwoPathCuts(columns, new double[]{3.0, 3.0});
            CutManager.TwoPathSeparationStats flowThree =
                    flowThreeManager.getLastTwoPathSeparationStats();
            CutManager flowAboveThreeManager = new CutManager(twoPathInstance);
            flowAboveThreeManager.separateTwoPathCuts(
                    columns, new double[]{3.0001, 3.0001});
            CutManager.TwoPathSeparationStats flowAboveThree =
                    flowAboveThreeManager.getLastTwoPathSeparationStats();
            strictFlowStop = flowThree.growthSteps() > flowThree.startNodes()
                    && flowAboveThree.growthSteps() == flowAboveThree.startNodes();

            for (CutManager.RobustRow row : first) {
                if ("2PATH".equals(row.getFamily())
                        && row.getSense() == CutManager.RobustRow.Sense.GE
                        && row.supportsExactPricingCertificate()
                        && Math.abs(row.getRhs() - 2.0) <= TINY_TOL
                        && row.getArcCoefficients().equals(expectedArcs)
                        && row.getRouteCoefficient(columns.get(0).getNodeSequence())
                            + row.getRouteCoefficient(columns.get(1).getNodeSequence())
                            < 4.0 - TINY_TOL) {
                    exactTwoPathRow = true;
                    break;
                }
            }
        } finally {
            restoreProperties(oldTwoPath);
        }

        if (!ordered.complete() || ordered.feasible()) {
            violations.add("ordered pred(S)->S->succ(S) infeasibility oracle");
        }
        if (!exactTwoPathRow || first.isEmpty()) {
            violations.add("violated two-path row separation");
        }
        if (!duplicateRowsFiltered || robustRowsAfterDuplicate < first.size()) {
            violations.add("two-path duplicate filtering");
        }
        if (!randomizedReplay || !differentSeedTrace) {
            violations.add("randomized two-path seed/replay growth trace");
        }
        if (!feasibilityCache) {
            violations.add("two-path complete-feasibility cache");
        }
        if (!deterministicFallback) {
            violations.add("two-path noise=0 single-trial fallback");
        }
        if (!limitedFailClosed) {
            violations.add("two-path state-limit fail-closed separation");
        }
        if (!strictFlowStop) {
            violations.add("two-path strict flow>3 growth stop");
        }

        if (violations.isEmpty()) {
            System.out.println("[OK] robust separation contract: RCI kappa/delta+, "
                    + "randomized/replayable two-path growth, cache, fail-closed ordered "
                    + "feasibility, row sense/rhs, violation and duplicate");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] robust separation contract: " + violation);
        }
        return violations.size();
    }

    private static int checkBranchingRowContract() {
        PDPTWInstance instance = buildTightFourRequestInstance();
        List<String> violations = new ArrayList<>();
        BitSet set = bitSet(instance.getPickupIndex(0), instance.getDeliveryIndex(0));
        pdp.branching.BranchingRule down =
                pdp.branching.BranchingRule.createSetOutflowDown(7, set, 2.4, 1, null);
        pdp.branching.BranchingRule up =
                pdp.branching.BranchingRule.createSetOutflowUp(8, set, 2.4, 1, null);

        if (down.getType() != pdp.branching.BranchingRule.BranchType.SET_OUTFLOW
                || !down.isLeftBranch() || down.getRowRhs() != 2.0
                || up.isLeftBranch() || up.getRowRhs() != 3.0
                || !down.supportsPricingDual()) {
            violations.add("set-outflow branch type, side or floor/ceil RHS");
        }

        BitSet copy = down.getVertexSet();
        copy.clear();
        if (down.getVertexSet().isEmpty()) {
            violations.add("branch vertex set is not immutable");
        }

        int[] route = {instance.getStartDepotIndex(), instance.getPickupIndex(0),
                instance.getDeliveryIndex(0), instance.getEndDepotIndex()};
        if (Math.abs(down.getRouteCoefficient(route, instance) - 1.0) > TINY_TOL) {
            violations.add("directed delta+(S) route coefficient");
        }

        pdp.labeling.ResourceExtensionFunction ref =
                new pdp.labeling.ResourceExtensionFunction(instance, null);
        ref.setBranchingRules(List.of(up));
        ref.setBranchingDuals(new double[]{2.0});
        double repairedRouteCost = 0.0;
        for (int i = 1; i < route.length; i++) {
            repairedRouteCost += ref.getForwardArcReducedCost(route[i - 1], route[i]);
        }
        double rawRouteCost = 0.0;
        for (int i = 1; i < route.length; i++) {
            rawRouteCost += instance.getTravelTime(route[i - 1], route[i]);
        }
        double expectedRouteCost = rawRouteCost
                - 2.0 * up.getRouteCoefficient(route, instance);
        if (Math.abs(repairedRouteCost - ref.repairedRouteDelta(route, true)
                - expectedRouteCost) > TINY_TOL
                || ref.countForwardDtiViolations(TINY_TOL) != 0) {
            violations.add("branch dual arc reduced-cost contribution or DTI repair");
        }

        MasterProblem master = new MasterProblem(instance);
        master.setBranchingRules(List.of(up));
        if (master.getNumConstraints() != instance.getNumRequests() + 2) {
            violations.add("branch row was not added to master layout");
        }

        if (violations.isEmpty()) {
            System.out.println("[OK] branching row contract: SET_OUTFLOW floor/ceil, "
                    + "directed route coefficient, master row and pricing dual");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] branching row contract: " + violation);
        }
        return violations.size();
    }

    private static int checkBranchingCgContract() {
        PDPTWInstance instance = buildWideThreeRequestInstance();
        List<String> violations = new ArrayList<>();
        BitSet set = bitSet(instance.getPickupIndex(0));
        pdp.branching.BranchingRule rule =
                pdp.branching.BranchingRule.createSetOutflowDown(21, set, 2.4, 1, null);
        pdp.colgen.ColumnGenerationSolver solver =
                new pdp.colgen.ColumnGenerationSolver(instance);
        solver.setEnableCuts(false);
        solver.setUseNGRoutes(false);
        solver.setPricingStrategy(
                pdp.labeling.BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL);
        solver.setBranchingRules(List.of(rule));
        int auditBefore = pdp.labeling.BidirectionalLabelingSolver.auditMismatchCount;
        pdp.colgen.ColumnGenerationSolver.CGResult result = solver.solve();

        if (result.getStatus() != pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                || !result.isLowerBoundProven()
                || result.getPositiveArtificialMass() > TINY_TOL
                || result.getPositiveRobustArtificialMass() > TINY_TOL) {
            violations.add("branch-constrained elementary CG certificate");
        }
        if (pdp.labeling.BidirectionalLabelingSolver.auditMismatchCount != auditBefore) {
            violations.add("branch-constrained reduced-cost audit");
        }

        if (violations.isEmpty()) {
            System.out.println("[OK] branching CG contract: SET_OUTFLOW node, "
                    + "elementary pricing certificate and direct RC audit");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] branching CG contract: " + violation);
        }
        return violations.size();
    }

    private static int checkDynamicHalfwayCases() {
        PDPTWInstance instance = buildTightFourRequestInstance();
        List<String> violations = new ArrayList<>();
        long directionSelections = 0;
        long ties = 0;
        long boundaryUpdates = 0;
        long boundaryLabels = 0;
        Map<String, String> oldProperties = setUnlimitedTinyPricingProperties();
        try {
            for (BidirectionalLabelingSolver.PricingStrategy strategy : new BidirectionalLabelingSolver.PricingStrategy[]{
                    BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC,
                    BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC_SW}) {
                BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, null);
                pricing.setPricingStrategy(strategy);
                pricing.setCuts(Collections.emptyList());
                pricing.setBranchingRules(Collections.emptyList());
                for (int caseId = 0; caseId < TINY_DUAL_CASES_PER_INSTANCE; caseId++) {
                    pricing.setDualPrices(fixedRequestDuals(instance.getNumRequests(), caseId),
                            -2.0 * (caseId % 4));
                    BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
                    BidirectionalLabelingSolver.PricingStats stats = result.getStats();
                    double lower = instance.getStartDepot().getReadyTime();
                    double upper = instance.getEndDepot().getDueTime();
                    if (!result.isExhaustive()
                            || stats.getForwardHalfwayBoundary()
                                < stats.getBackwardHalfwayBoundary() - TINY_TOL
                            || stats.getHalfwayTime()
                                < stats.getBackwardHalfwayBoundary() - TINY_TOL
                            || stats.getHalfwayTime()
                                > stats.getForwardHalfwayBoundary() + TINY_TOL
                            || stats.getHalfwayTime() < lower - TINY_TOL
                            || stats.getHalfwayTime() > upper + TINY_TOL) {
                        violations.add(String.format(Locale.ROOT,
                                "%s case=%d final boundary/H contract HF=%.6f HB=%.6f H=%.6f",
                                strategy, caseId, stats.getForwardHalfwayBoundary(),
                                stats.getBackwardHalfwayBoundary(), stats.getHalfwayTime()));
                    }
                    directionSelections += stats.getForwardDirectionSelections()
                            + stats.getBackwardDirectionSelections();
                    ties += stats.getDirectionSelectionTies();
                    boundaryUpdates += stats.getForwardHalfwayUpdates()
                            + stats.getBackwardHalfwayUpdates();
                    boundaryLabels += stats.getForwardBoundaryLabelsAccepted()
                            + stats.getBackwardBoundaryLabelsAccepted();
                }
            }
        } finally {
            restoreProperties(oldProperties);
        }
        if (directionSelections == 0) violations.add("no dynamic direction selections");
        if (ties == 0) violations.add("no forward tie selection observed");
        if (boundaryUpdates == 0) violations.add("no H_F/H_B updates observed");
        if (violations.isEmpty()) {
            System.out.printf("[OK] dynamic half-way contract: directions=%d ties=%d "
                    + "boundaryUpdates=%d retainedBoundaryLabels=%d%n",
                    directionSelections, ties, boundaryUpdates, boundaryLabels);
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] dynamic half-way contract: " + violation);
        }
        return violations.size();
    }

    /**
     * Route-level certificate for the final dynamic half-way merge. The target
     * route has a single non-depot forward merge candidate after the final H,
     * and its last delivery label is never expanded toward the end depot.
     */
    private static int checkDynamicHalfwayFinalMergeCertificate() {
        PDPTWInstance instance = buildDynamicFinalMergeInstance();
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> allRoutes = oracle.enumerateAllRoutes();
        double[] requestDuals = {3.9, 4.2};
        double fleetDual = 0.0;
        int[] target = {
                instance.getStartDepotIndex(),
                instance.getPickupIndex(0),
                instance.getDeliveryIndex(0),
                instance.getPickupIndex(1),
                instance.getDeliveryIndex(1),
                instance.getEndDepotIndex()
        };
        String targetKey = Arrays.toString(target);
        List<TinyRoute> negativeRoutes = new ArrayList<>();
        for (TinyRoute route : allRoutes) {
            if (route.reducedCost(requestDuals, fleetDual) < -TINY_TOL) {
                negativeRoutes.add(route);
            }
        }
        TinyRoute targetDirect = oracle.evaluateRoute(target);
        boolean oracleValid = allRoutes.size() == 3
                && negativeRoutes.size() == 1
                && Arrays.equals(negativeRoutes.get(0).nodes, target)
                && targetDirect != null
                && Math.abs(targetDirect.cost - 8.0) <= TINY_TOL
                && Math.abs(targetDirect.reducedCost(requestDuals, fleetDual) + 0.1)
                    <= TINY_TOL;

        double[] targetTimes = routeServiceStartTimes(instance, target);
        double expectedHalfway = 15.0;
        double lastDeliveryTime = targetTimes[target.length - 2];
        boolean uniqueFinalMergeVertex = Math.abs(lastDeliveryTime - 16.0) <= TINY_TOL;
        for (int i = 1; i < target.length - 2; i++) {
            uniqueFinalMergeVertex &= targetTimes[i] <= expectedHalfway + TINY_TOL;
        }

        BidirectionalLabelingSolver.PricingStrategy[] strategies = {
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL,
                BidirectionalLabelingSolver.PricingStrategy.FORWARD_ONLY,
                BidirectionalLabelingSolver.PricingStrategy.BACKWARD_ONLY,
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC,
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC_SW
        };
        int failures = oracleValid && uniqueFinalMergeVertex ? 0 : 1;
        if (!oracleValid || !uniqueFinalMergeVertex) {
            System.out.printf("[FAIL] dynamic final-merge oracle: routes=%d negative=%d "
                            + "target=%s cost=%s rc=%s times=%s%n",
                    allRoutes.size(), negativeRoutes.size(), targetDirect != null,
                    targetDirect == null ? "NaN" : Double.toString(targetDirect.cost),
                    targetDirect == null ? "NaN" : Double.toString(
                            targetDirect.reducedCost(requestDuals, fleetDual)),
                    Arrays.toString(targetTimes));
        }

        long totalBoundaryLabels = 0;
        long totalMergePairs = 0;
        for (BidirectionalLabelingSolver.PricingStrategy strategy : strategies) {
            BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, null);
            pricing.setPricingStrategy(strategy);
            pricing.setCuts(Collections.emptyList());
            pricing.setBranchingRules(Collections.emptyList());
            pricing.setDualPrices(requestDuals, fleetDual);
            int auditBefore = BidirectionalLabelingSolver.auditMismatchCount;
            BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
            BidirectionalLabelingSolver.PricingStats stats = result.getStats();
            Map<String, BidirectionalLabelingSolver.PricingRoute> returned = new HashMap<>();
            boolean routeAudit = true;
            for (BidirectionalLabelingSolver.PricingRoute route : result.getRoutes()) {
                String key = Arrays.toString(route.nodes);
                TinyRoute direct = oracle.evaluateRoute(route.nodes);
                if (direct == null || returned.put(key, route) != null
                        || Math.abs(route.cost - direct.cost) > TINY_TOL
                        || Math.abs(route.reducedCost
                            - direct.reducedCost(requestDuals, fleetDual)) > TINY_TOL) {
                    routeAudit = false;
                }
            }
            boolean commonValid = result.isExhaustive()
                    && result.getTermination()
                        == BidirectionalLabelingSolver.PricingTermination.COMPLETE
                    && result.getTriggeredLimits().isEmpty()
                    && BidirectionalLabelingSolver.auditMismatchCount == auditBefore
                    && returned.size() == 1
                    && returned.containsKey(targetKey)
                    && routeAudit
                    && Math.abs(result.getBestReducedCost() + 0.1) <= TINY_TOL;

            boolean dynamicValid = true;
            if (strategy == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC
                    || strategy
                    == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC_SW) {
                totalBoundaryLabels += stats.getForwardBoundaryLabelsAccepted()
                        + stats.getBackwardBoundaryLabelsAccepted();
                totalMergePairs += stats.getMergePairsChecked();
                dynamicValid = Math.abs(stats.getForwardHalfwayBoundary()
                                    - expectedHalfway) <= TINY_TOL
                        && Math.abs(stats.getBackwardHalfwayBoundary()
                                    - expectedHalfway) <= TINY_TOL
                        && Math.abs(stats.getHalfwayTime() - expectedHalfway) <= TINY_TOL
                        && stats.getMaxForwardExpandedTime() + TINY_TOL
                            < lastDeliveryTime
                        && stats.getForwardBoundaryLabelsAccepted() > 0
                        && stats.getBackwardBoundaryLabelsAccepted() > 0
                        && stats.getForwardMergeCandidates() > 0
                        && stats.getMergePairsChecked() > 0
                        && stats.getForwardDirectionSelections() > 0
                        && stats.getBackwardDirectionSelections() > 0
                        && stats.getDirectionSelectionTies() > 0
                        && stats.getForwardHalfwayUpdates()
                            + stats.getBackwardHalfwayUpdates() > 0;
            }
            if (commonValid && dynamicValid) continue;

            System.out.printf("[FAIL] dynamic final-merge %s: routes=%s termination=%s "
                            + "limits=%s best=%.12f H=%.6f HF=%.6f HB=%.6f "
                            + "maxF=%.6f boundary=%d/%d merge=%d/%d dir=%d/%d ties=%d%n",
                    strategy, returned.keySet(), result.getTermination(),
                    result.getTriggeredLimits(), result.getBestReducedCost(),
                    stats.getHalfwayTime(), stats.getForwardHalfwayBoundary(),
                    stats.getBackwardHalfwayBoundary(), stats.getMaxForwardExpandedTime(),
                    stats.getForwardBoundaryLabelsAccepted(),
                    stats.getBackwardBoundaryLabelsAccepted(),
                    stats.getForwardMergeCandidates(), stats.getMergePairsChecked(),
                    stats.getForwardDirectionSelections(),
                    stats.getBackwardDirectionSelections(),
                    stats.getDirectionSelectionTies());
            failures++;
        }

        if (failures == 0) {
            System.out.printf("[OK] dynamic final-merge certificate: %d routes, unique "
                            + "negative=%s rc=-0.100000000, H=15, lastDelivery=16, "
                            + "dynamicBoundaryLabels=%d mergePairs=%d%n",
                    allRoutes.size(), targetKey, totalBoundaryLabels, totalMergePairs);
        }
        return failures;
    }

    private static double[] routeServiceStartTimes(PDPTWInstance instance, int[] route) {
        double[] times = new double[route.length];
        times[0] = Math.max(0.0, instance.getNode(route[0]).getReadyTime());
        for (int i = 1; i < route.length; i++) {
            int previous = route[i - 1];
            int current = route[i];
            double arrival = times[i - 1]
                    + instance.getNode(previous).getServiceTime()
                    + instance.getTravelTime(previous, current);
            times[i] = Math.max(arrival, instance.getNode(current).getReadyTime());
        }
        return times;
    }

    private static boolean checkSubsetRowMergeCase(SubsetRowCut cut,
                                                    BitSet forwardOpen,
                                                    BitSet backwardOpen,
                                                    int forwardVisits,
                                                    int backwardVisits) {
        BitSet union = (BitSet) forwardOpen.clone();
        union.or(backwardOpen);
        int directVisits = forwardVisits + backwardVisits - union.cardinality();
        double partial = -cut.getSigma()
                * (cut.coefficientForRelevantVisits(forwardVisits)
                + cut.coefficientForRelevantVisits(backwardVisits));
        double corrected = partial + cut.mergeCorrection(
                forwardOpen, backwardOpen, forwardVisits, backwardVisits);
        double expected = -cut.getSigma() * cut.coefficientForRelevantVisits(directVisits);
        return Math.abs(corrected - expected) <= TINY_TOL;
    }

    private static BitSet bitSet(int... requestIds) {
        BitSet bits = new BitSet();
        for (int requestId : requestIds) bits.set(requestId);
        return bits;
    }

    private static int[] routeForRequests(PDPTWInstance instance, int... requestIds) {
        int[] route = new int[2 + 2 * requestIds.length];
        int p = 0;
        route[p++] = instance.getStartDepotIndex();
        for (int requestId : requestIds) {
            route[p++] = instance.getPickupIndex(requestId);
            route[p++] = instance.getDeliveryIndex(requestId);
        }
        route[p] = instance.getEndDepotIndex();
        return route;
    }

    private static int checkStaticHalfwayBoundaryCases() {
        int failures = 0;
        failures += checkStaticHalfwayCase(
                buildHalfwayDeliveryMergeInstance(), 5.0, 8.0, 1, 1);
        failures += checkStaticHalfwayCase(
                buildHalfwayPickupMergeInstance(), 0.0, 6.0, 1, 0);
        failures += checkStaticHalfwayCase(
                buildHalfwayEarlyClosureInstance(), 3.0, 15.0, 0, 0);
        if (failures == 0) {
            System.out.println("[OK] static half-way boundary contract: equality, crossing, "
                    + "pickup/delivery merge and early end closure");
        }
        return failures;
    }

    private static int checkStaticHalfwayCase(PDPTWInstance instance,
                                               double expectedMaxForwardExpanded,
                                               double expectedMinBackwardExpanded,
                                               long expectedForwardBoundary,
                                               long expectedBackwardBoundary) {
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> allRoutes = oracle.enumerateAllRoutes();
        if (allRoutes.size() != 1) {
            System.out.printf("[FAIL] %s expected one feasible route, found %d%n",
                    instance.getName(), allRoutes.size());
            return 1;
        }

        double[] duals = new double[instance.getNumRequests()];
        Arrays.fill(duals, 20.0);
        BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, null);
        pricing.setCuts(Collections.emptyList());
        pricing.setBranchingRules(Collections.emptyList());
        pricing.setDualPrices(duals, 0.0);
        double expectedHalfway = (instance.getStartDepot().getReadyTime()
                + instance.getEndDepot().getDueTime()) / 2.0;
        int failures = 0;
        BidirectionalLabelingSolver.PricingStrategy[] staticStrategies = {
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_STATIC,
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_STATIC_SW
        };
        for (BidirectionalLabelingSolver.PricingStrategy strategy : staticStrategies) {
            pricing.setPricingStrategy(strategy);
            BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
            BidirectionalLabelingSolver.PricingStats stats = result.getStats();
            TinyRoute direct = result.getRoutes().size() == 1
                    ? oracle.evaluateRoute(result.getRoutes().get(0).nodes) : null;
            boolean ok = result.isExhaustive()
                    && result.getTermination()
                        == BidirectionalLabelingSolver.PricingTermination.COMPLETE
                    && result.getRoutes().size() == 1
                    && direct != null
                    && Math.abs(stats.getHalfwayTime() - expectedHalfway) <= TINY_TOL
                    && Math.abs(stats.getMaxForwardExpandedTime()
                        - expectedMaxForwardExpanded) <= TINY_TOL
                    && Math.abs(stats.getMinBackwardExpandedLatestTime()
                        - expectedMinBackwardExpanded) <= TINY_TOL
                    && stats.getForwardBoundaryLabelsAccepted() == expectedForwardBoundary
                    && stats.getBackwardBoundaryLabelsAccepted() == expectedBackwardBoundary;
            if (ok) continue;

            System.out.printf("[FAIL] %s %s boundary: routes=%d termination=%s h=%.6f "
                            + "maxF=%.6f minB=%.6f boundary=%d/%d%n",
                    instance.getName(), strategy, result.getRoutes().size(),
                    result.getTermination(), stats.getHalfwayTime(),
                    stats.getMaxForwardExpandedTime(),
                    stats.getMinBackwardExpandedLatestTime(),
                    stats.getForwardBoundaryLabelsAccepted(),
                    stats.getBackwardBoundaryLabelsAccepted());
            failures++;
        }
        return failures;
    }

    private static int checkDominanceCounterexamples() {
        BitSet smallerCompleted = new BitSet();
        smallerCompleted.set(0);
        BitSet largerCompleted = (BitSet) smallerCompleted.clone();
        largerCompleted.set(1);
        BitSet empty = new BitSet();
        BitSet smallerOpen = new BitSet();
        smallerOpen.set(0);
        BitSet largerOpen = (BitSet) smallerOpen.clone();
        largerOpen.set(1);
        BitSet differentNg = new BitSet();
        differentNg.set(0);

        Label forwardBase = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[0]);
        Label forwardCompletedLarger = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                largerCompleted, empty, empty, new int[0]);
        Label backwardBase = dominanceLabel(false, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[0]);
        Label backwardCompletedLarger = dominanceLabel(false, 1, 0.0, 10.0, 0.0,
                largerCompleted, empty, empty, new int[0]);
        Label forwardOpenSmaller = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                empty, smallerOpen, empty, new int[0]);
        Label forwardOpenLarger = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                empty, largerOpen, empty, new int[0]);
        Label backwardOpenSmaller = dominanceLabel(false, 1, 0.0, 10.0, 0.0,
                empty, smallerOpen, empty, new int[0]);
        Label backwardOpenLarger = dominanceLabel(false, 1, 0.0, 10.0, 0.0,
                empty, largerOpen, empty, new int[0]);

        List<String> violations = new ArrayList<>();
        dominanceCheck(violations, "forward completed subset",
                forwardBase.dominates(forwardCompletedLarger)
                        && forwardBase.dominates(forwardCompletedLarger,
                            Label.DominanceMode.WEAK)
                        && !forwardCompletedLarger.dominates(forwardBase));
        dominanceCheck(violations, "backward completed subset",
                backwardBase.dominates(backwardCompletedLarger)
                        && backwardBase.dominates(backwardCompletedLarger,
                            Label.DominanceMode.WEAK)
                        && !backwardCompletedLarger.dominates(backwardBase));
        dominanceCheck(violations, "open subset",
                forwardOpenSmaller.dominates(forwardOpenLarger)
                        && !forwardOpenSmaller.dominates(forwardOpenLarger,
                            Label.DominanceMode.WEAK)
                        && !forwardOpenLarger.dominates(forwardOpenSmaller));
        dominanceCheck(violations, "backward open subset",
                backwardOpenSmaller.dominates(backwardOpenLarger)
                        && !backwardOpenSmaller.dominates(backwardOpenLarger,
                            Label.DominanceMode.WEAK)
                        && !backwardOpenLarger.dominates(backwardOpenSmaller));
        BitSet incomparableOpenA = new BitSet();
        incomparableOpenA.set(0);
        BitSet incomparableOpenB = new BitSet();
        incomparableOpenB.set(1);
        Label forwardOpenA = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                empty, incomparableOpenA, empty, new int[0]);
        Label forwardOpenB = dominanceLabel(true, 1, 1.0, 11.0, 0.0,
                empty, incomparableOpenB, empty, new int[0]);
        Label backwardOpenA = dominanceLabel(false, 1, 0.0, 11.0, 0.0,
                empty, incomparableOpenA, empty, new int[0]);
        Label backwardOpenB = dominanceLabel(false, 1, 1.0, 10.0, 0.0,
                empty, incomparableOpenB, empty, new int[0]);
        dominanceCheck(violations, "heuristic ignore-open forward only",
                !forwardOpenA.dominates(forwardOpenB, Label.DominanceMode.STRONG)
                        && !forwardOpenA.dominates(forwardOpenB,
                            Label.DominanceMode.WEAK)
                        && forwardOpenA.dominates(forwardOpenB,
                            Label.DominanceMode.HEURISTIC_IGNORE_OPEN)
                        && !forwardOpenB.dominates(forwardOpenA,
                            Label.DominanceMode.HEURISTIC_IGNORE_OPEN));
        dominanceCheck(violations, "heuristic ignore-open backward only",
                !backwardOpenA.dominates(backwardOpenB, Label.DominanceMode.STRONG)
                        && !backwardOpenA.dominates(backwardOpenB,
                            Label.DominanceMode.WEAK)
                        && backwardOpenA.dominates(backwardOpenB,
                            Label.DominanceMode.HEURISTIC_IGNORE_OPEN)
                        && !backwardOpenB.dominates(backwardOpenA,
                            Label.DominanceMode.HEURISTIC_IGNORE_OPEN)
                        && !forwardCompletedLarger.dominates(forwardBase,
                            Label.DominanceMode.HEURISTIC_IGNORE_OPEN));
        Label forwardLater = dominanceLabel(true, 1, 0.0, 11.0, 0.0,
                smallerCompleted, empty, empty, new int[0]);
        dominanceCheck(violations, "forward later time",
                !forwardLater.dominates(forwardBase) && forwardBase.dominates(forwardLater));
        Label backwardEarlier = dominanceLabel(false, 1, 0.0, 9.0, 0.0,
                smallerCompleted, empty, empty, new int[0]);
        dominanceCheck(violations, "backward earlier latest time",
                !backwardEarlier.dominates(backwardBase)
                        && backwardBase.dominates(backwardEarlier));
        Label backwardDurationUnsafe = durationDominanceLabel(1, 0.0, 12.0, 0.0,
                smallerCompleted, empty, empty, new int[0], 18.0, 35.0);
        Label backwardDurationSafe = durationDominanceLabel(1, 1.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[0], 8.0, 20.0);
        Label backwardDurationBest = durationDominanceLabel(1, 0.0, 12.0, 0.0,
                smallerCompleted, empty, empty, new int[0], 7.0, 19.0);
        dominanceCheck(violations, "backward suffix arrival-function resource",
                !backwardDurationUnsafe.dominates(backwardDurationSafe)
                        && backwardDurationBest.dominates(backwardDurationSafe));
        Label worseReducedCost = dominanceLabel(true, 1, 1.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[0]);
        dominanceCheck(violations, "worse reduced cost",
                !worseReducedCost.dominates(forwardBase)
                        && forwardBase.dominates(worseReducedCost));
        Label worseLoad = dominanceLabel(true, 1, 0.0, 10.0, 1.0,
                smallerCompleted, empty, empty, new int[0]);
        dominanceCheck(violations, "worse load",
                !worseLoad.dominates(forwardBase) && forwardBase.dominates(worseLoad));
        Label srZero = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{0});
        Label srOne = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{1});
        dominanceCheck(violations, "different SR state",
                !srZero.dominates(srOne) && !srOne.dominates(srZero));

        SubsetRowCut srA = new SubsetRowCut(1, Set.of(0, 1, 2), 2);
        srA.setSigma(-2.0);
        List<SubsetRowCut> oneSr = List.of(srA);
        Label srOddCheap = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{1});
        Label srEvenWithSlack = dominanceLabel(true, 1, 2.1, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{0});
        Label srEvenWithoutSlack = dominanceLabel(true, 1, 1.9, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{0});
        dominanceCheck(violations, "tailored SR one-cut penalty slack",
                srOddCheap.dominates(srEvenWithSlack, Label.DominanceMode.STRONG,
                        Label.SrDominanceMode.TAILORED, oneSr)
                        && !srOddCheap.dominates(srEvenWithoutSlack,
                            Label.DominanceMode.STRONG,
                            Label.SrDominanceMode.TAILORED, oneSr)
                        && !srOddCheap.dominates(srEvenWithSlack));
        dominanceCheck(violations, "tailored SR favorable parity",
                srZero.dominates(srOne, Label.DominanceMode.STRONG,
                        Label.SrDominanceMode.TAILORED, oneSr));
        Label srTwo = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{2});
        dominanceCheck(violations, "tailored SR equal residue ignores full count",
                !srTwo.dominates(srZero)
                        && srTwo.dominates(srZero, Label.DominanceMode.STRONG,
                            Label.SrDominanceMode.TAILORED, oneSr));

        Label srOddOpenSmaller = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                empty, smallerOpen, empty, new int[]{1});
        Label srEvenOpenLarger = dominanceLabel(true, 1, 2.1, 10.0, 0.0,
                empty, largerOpen, empty, new int[]{0});
        dominanceCheck(violations, "tailored SR with strong open subset",
                srOddOpenSmaller.dominates(srEvenOpenLarger,
                        Label.DominanceMode.STRONG,
                        Label.SrDominanceMode.TAILORED, oneSr)
                        && !srOddOpenSmaller.dominates(srEvenOpenLarger,
                            Label.DominanceMode.WEAK,
                            Label.SrDominanceMode.TAILORED, oneSr)
                        && !srEvenOpenLarger.dominates(srOddOpenSmaller,
                            Label.DominanceMode.STRONG,
                            Label.SrDominanceMode.TAILORED, oneSr));

        Label backwardOddCheap = dominanceLabel(false, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{1});
        Label backwardEvenWithSlack = dominanceLabel(false, 1, 2.1, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{0});
        dominanceCheck(violations, "tailored SR backward analogue",
                backwardOddCheap.dominates(backwardEvenWithSlack,
                        Label.DominanceMode.STRONG,
                        Label.SrDominanceMode.TAILORED, oneSr));

        SubsetRowCut srB = new SubsetRowCut(2, Set.of(1, 2, 3), 2);
        srB.setSigma(-1.5);
        List<SubsetRowCut> twoSr = List.of(srA, srB);
        Label twoOddCheap = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{1, 1});
        Label twoEvenWithSlack = dominanceLabel(true, 1, 3.6, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{0, 0});
        Label twoEvenWithoutSlack = dominanceLabel(true, 1, 3.4, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[]{0, 0});
        dominanceCheck(violations, "tailored SR multi-cut accumulated slack",
                twoOddCheap.dominates(twoEvenWithSlack, Label.DominanceMode.STRONG,
                        Label.SrDominanceMode.TAILORED, twoSr)
                        && !twoOddCheap.dominates(twoEvenWithoutSlack,
                            Label.DominanceMode.STRONG,
                            Label.SrDominanceMode.TAILORED, twoSr));

        srA.setSigma(0.0);
        dominanceCheck(violations, "tailored SR zero dual ignores parity",
                srZero.dominates(srOne, Label.DominanceMode.STRONG,
                        Label.SrDominanceMode.TAILORED, oneSr));
        srA.setSigma(0.25);
        dominanceCheck(violations, "tailored SR invalid positive dual falls back",
                !srZero.dominates(srOne, Label.DominanceMode.STRONG,
                        Label.SrDominanceMode.TAILORED, oneSr));
        srA.setSigma(-2.0);
        Label srOneNgDifferent = dominanceLabel(true, 1, 2.1, 10.0, 0.0,
                smallerCompleted, empty, differentNg, new int[]{1});
        dominanceCheck(violations, "tailored SR retains NG equality guard",
                !srZero.dominates(srOneNgDifferent, Label.DominanceMode.STRONG,
                        Label.SrDominanceMode.TAILORED, oneSr)
                        && !srOneNgDifferent.dominates(srZero,
                            Label.DominanceMode.STRONG,
                            Label.SrDominanceMode.TAILORED, oneSr));

        PDPTWInstance ngInstance = buildWideThreeRequestInstance();
        BidirectionalLabelingSolver ngPricing = new BidirectionalLabelingSolver(
                ngInstance, new NGRouteManager(ngInstance, 2));
        ngPricing.setPricingStrategy(
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL);
        ngPricing.setSrDominanceMode(Label.SrDominanceMode.TAILORED);
        ngPricing.setCuts(oneSr);
        BidirectionalLabelingSolver.PricingResult ngResult = ngPricing.solvePricing();
        dominanceCheck(violations, "NG pricing falls back from tailored SR",
                ngResult.getStats().getSrDominanceMode()
                        == Label.SrDominanceMode.CONSERVATIVE);
        Label ngDifferent = dominanceLabel(true, 1, 0.0, 10.0, 0.0,
                smallerCompleted, empty, differentNg, new int[0]);
        dominanceCheck(violations, "different NG state",
                !forwardBase.dominates(ngDifferent) && !ngDifferent.dominates(forwardBase));
        dominanceCheck(violations, "different direction",
                !forwardBase.dominates(backwardBase) && !backwardBase.dominates(forwardBase));
        Label otherNode = dominanceLabel(true, 2, 0.0, 10.0, 0.0,
                smallerCompleted, empty, empty, new int[0]);
        dominanceCheck(violations, "different node",
                !forwardBase.dominates(otherNode) && !otherNode.dominates(forwardBase));

        if (violations.isEmpty()) {
            System.out.println("[OK] dominance contract: strong/weak exact rules, heuristic "
                    + "ignore-open mode, Jepsen SR tailored slack and all resource/state guards");
            return 0;
        }
        for (String violation : violations) {
            System.out.println("[FAIL] dominance contract: " + violation);
        }
        return violations.size();
    }

    private static Label dominanceLabel(boolean forward, int node,
                                        double reducedCost, double time, double load,
                                        BitSet completed, BitSet open, BitSet ng,
                                        int[] srVisits) {
        return new Label(forward, node, reducedCost, time, load,
                completed, open, ng, srVisits, Collections.singletonList(node));
    }

    private static Label durationDominanceLabel(int node, double reducedCost,
                                                double latestTime, double load,
                                                BitSet completed, BitSet open, BitSet ng,
                                                int[] srVisits, double suffixTransitTime,
                                                double suffixReadyFloor) {
        return new Label(false, node, reducedCost, latestTime, load,
                completed, open, ng, srVisits, Collections.singletonList(node),
                true, suffixTransitTime, suffixReadyFloor);
    }

    private static void dominanceCheck(List<String> violations, String name, boolean condition) {
        if (!condition) violations.add(name);
    }

    private static int checkTinyInstance(PDPTWInstance instance, int expectedRouteCount) {
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> allRoutes = oracle.enumerateAllRoutes();
        BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, null);
        pricing.setCuts(Collections.emptyList());
        pricing.setBranchingRules(Collections.emptyList());

        int failures = 0;
        int failedCases = 0;
        int negativeCases = 0;
        int noNegativeCases = 0;
        EnumMap<BidirectionalLabelingSolver.PricingStrategy, Integer> auditedRoutes =
                new EnumMap<>(BidirectionalLabelingSolver.PricingStrategy.class);
        long staticForwardBoundaryLabels = 0;
        long staticBackwardBoundaryLabels = 0;
        if (allRoutes.size() != expectedRouteCount) {
            System.out.printf("[FAIL] %s route count expected=%d actual=%d%n",
                    instance.getName(), expectedRouteCount, allRoutes.size());
            failures++;
        }
        for (int caseId = 0; caseId < TINY_DUAL_CASES_PER_INSTANCE; caseId++) {
            double[] requestDuals = fixedRequestDuals(instance.getNumRequests(), caseId);
            double fleetDual = -2.0 * (caseId % 4);
            double expectedMin = 0.0;
            for (TinyRoute route : allRoutes) {
                expectedMin = Math.min(expectedMin,
                        route.reducedCost(requestDuals, fleetDual));
            }
            if (expectedMin < -TINY_TOL) negativeCases++;
            else noNegativeCases++;

            int caseFailures = 0;
            double fullMin = Double.NaN;
            for (BidirectionalLabelingSolver.PricingStrategy strategy
                    : TINY_PRICING_STRATEGIES) {
                int auditBefore = BidirectionalLabelingSolver.auditMismatchCount;
                pricing.setPricingStrategy(strategy);
                pricing.setDualPrices(requestDuals, fleetDual);
                BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
                String context = instance.getName() + " " + strategy + " dual=" + caseId;
                if (!result.isExhaustive()
                        || result.getTermination()
                        != BidirectionalLabelingSolver.PricingTermination.COMPLETE) {
                    System.out.printf("[FAIL] %s incomplete pricing: %s limits=%s%n",
                            context, result.getTermination(), result.getTriggeredLimits());
                    caseFailures++;
                }
                if (BidirectionalLabelingSolver.auditMismatchCount != auditBefore) {
                    System.out.printf("[FAIL] %s internal RC audit mismatch%n", context);
                    caseFailures++;
                }

                BidirectionalLabelingSolver.PricingStats stats = result.getStats();
                double expectedHalfway = (instance.getStartDepot().getReadyTime()
                        + instance.getEndDepot().getDueTime()) / 2.0;
                if (stats.getPricingStrategy() != strategy) {
                    System.out.printf("[FAIL] %s stats reported strategy=%s%n",
                            context, stats.getPricingStrategy());
                    caseFailures++;
                }
                boolean staticHalfway = strategy
                        == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_STATIC
                        || strategy
                        == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_STATIC_SW;
                boolean dynamicHalfway = strategy
                        == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC
                        || strategy
                        == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC_SW;
                if (staticHalfway) {
                    staticForwardBoundaryLabels += stats.getForwardBoundaryLabelsAccepted();
                    staticBackwardBoundaryLabels += stats.getBackwardBoundaryLabelsAccepted();
                    if (Math.abs(stats.getHalfwayTime() - expectedHalfway) > TINY_TOL
                            || (Double.isFinite(stats.getMaxForwardExpandedTime())
                                && stats.getMaxForwardExpandedTime()
                                    > expectedHalfway + TINY_TOL)
                            || (Double.isFinite(stats.getMinBackwardExpandedLatestTime())
                                && stats.getMinBackwardExpandedLatestTime()
                                    <= expectedHalfway + 1e-9)) {
                        System.out.printf("[FAIL] %s halfway stats h=%.12f maxF=%.12f minB=%.12f%n",
                                context, stats.getHalfwayTime(),
                                stats.getMaxForwardExpandedTime(),
                                stats.getMinBackwardExpandedLatestTime());
                        caseFailures++;
                    }
                } else if (dynamicHalfway) {
                    double startBound = instance.getStartDepot().getReadyTime();
                    double endBound = instance.getEndDepot().getDueTime();
                    if (!Double.isFinite(stats.getHalfwayTime())
                            || !Double.isFinite(stats.getForwardHalfwayBoundary())
                            || !Double.isFinite(stats.getBackwardHalfwayBoundary())
                            || stats.getForwardHalfwayBoundary()
                                < stats.getBackwardHalfwayBoundary() - TINY_TOL
                            || stats.getHalfwayTime() < startBound - TINY_TOL
                            || stats.getHalfwayTime() > endBound + TINY_TOL
                            || stats.getForwardDirectionSelections()
                                + stats.getBackwardDirectionSelections() == 0) {
                        System.out.printf("[FAIL] %s dynamic boundary stats H=%.12f HF=%.12f HB=%.12f%n",
                                context, stats.getHalfwayTime(),
                                stats.getForwardHalfwayBoundary(),
                                stats.getBackwardHalfwayBoundary());
                        caseFailures++;
                    }
                } else if (Double.isFinite(stats.getHalfwayTime())
                        || stats.getForwardBoundaryLabelsAccepted() != 0
                        || stats.getBackwardBoundaryLabelsAccepted() != 0) {
                    System.out.printf("[FAIL] %s non-static mode exposed halfway truncation%n",
                            context);
                    caseFailures++;
                }
                Label.DominanceMode expectedBackwardDominance = strategy
                        == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_STATIC_SW
                        || strategy
                        == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_DYNAMIC_SW
                        ? Label.DominanceMode.WEAK : Label.DominanceMode.STRONG;
                if (stats.getForwardDominanceMode() != Label.DominanceMode.STRONG
                        || stats.getBackwardDominanceMode() != expectedBackwardDominance) {
                    System.out.printf("[FAIL] %s dominance stats forward/backward=%s/%s%n",
                            context, stats.getForwardDominanceMode(),
                            stats.getBackwardDominanceMode());
                    caseFailures++;
                }
                if (strategy == BidirectionalLabelingSolver.PricingStrategy.FORWARD_ONLY
                        && (stats.getForwardLabelsProcessed() == 0
                            || stats.getBackwardLabelsCreated() != 1
                            || stats.getBackwardLabelsAccepted() != 1
                            || stats.getBackwardLabelsProcessed() != 0
                            || !Double.isInfinite(stats.getMinBackwardExpandedLatestTime())
                            || stats.getMinBackwardExpandedLatestTime() < 0.0
                            || stats.getForwardMergeCandidates() == 0
                            || stats.getMergePairsChecked() == 0)) {
                    System.out.printf("[FAIL] %s direction stats forward/backward=%d/%d%n",
                            context, stats.getForwardLabelsProcessed(),
                            stats.getBackwardLabelsProcessed());
                    caseFailures++;
                }
                if (strategy == BidirectionalLabelingSolver.PricingStrategy.BACKWARD_ONLY
                        && (stats.getForwardLabelsCreated() != 1
                            || stats.getForwardLabelsAccepted() != 1
                            || stats.getForwardLabelsProcessed() != 0
                            || stats.getBackwardLabelsProcessed() == 0
                            || !Double.isInfinite(stats.getMaxForwardExpandedTime())
                            || stats.getMaxForwardExpandedTime() > 0.0
                            || stats.getForwardMergeCandidates() == 0
                            || stats.getMergePairsChecked() == 0)) {
                    System.out.printf("[FAIL] %s direction stats forward/backward=%d/%d%n",
                            context, stats.getForwardLabelsProcessed(),
                            stats.getBackwardLabelsProcessed());
                    caseFailures++;
                }

                double actualMin = 0.0;
                Set<String> seen = new HashSet<>();
                for (BidirectionalLabelingSolver.PricingRoute route : result.getRoutes()) {
                    auditedRoutes.merge(strategy, 1, Integer::sum);
                    actualMin = Math.min(actualMin, route.reducedCost);
                    TinyRoute direct = oracle.evaluateRoute(route.nodes);
                    if (direct == null) {
                        System.out.printf("[FAIL] %s infeasible returned route=%s%n",
                                context, Arrays.toString(route.nodes));
                        caseFailures++;
                        continue;
                    }
                    double directRc = direct.reducedCost(requestDuals, fleetDual);
                    if (Math.abs(route.cost - direct.cost) > TINY_TOL
                            || Math.abs(route.reducedCost - directRc) > TINY_TOL) {
                        System.out.printf("[FAIL] %s direct audit route=%s "
                                        + "cost %.12f/%.12f rc %.12f/%.12f%n",
                                context, Arrays.toString(route.nodes),
                                route.cost, direct.cost, route.reducedCost, directRc);
                        caseFailures++;
                    }
                    String key = Arrays.toString(route.nodes);
                    if (!seen.add(key)) {
                        System.out.printf("[FAIL] %s duplicate returned route=%s%n",
                                context, key);
                        caseFailures++;
                    }
                }

                if (Math.abs(expectedMin - actualMin) > TINY_TOL) {
                    System.out.printf("[FAIL] %s min RC expected=%.12f actual=%.12f%n",
                            context, expectedMin, actualMin);
                    caseFailures++;
                }
                if (strategy == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL) {
                    fullMin = actualMin;
                } else if (Double.isFinite(fullMin)
                        && Math.abs(fullMin - actualMin) > TINY_TOL) {
                    System.out.printf("[FAIL] %s full/static min RC %.12f/%.12f%n",
                            context, fullMin, actualMin);
                    caseFailures++;
                }
            }
            if (caseFailures > 0) failedCases++;
            failures += caseFailures;
        }

        if (failures == 0) {
            System.out.printf("[OK] %s: %d routes, %d dual cases x %d strategies "
                            + "(negative=%d, no-negative=%d), audited=%s, "
                            + "staticBoundaryAccepted=%d/%d%n",
                    instance.getName(), allRoutes.size(), TINY_DUAL_CASES_PER_INSTANCE,
                    TINY_PRICING_STRATEGIES.length, negativeCases, noNegativeCases,
                    auditedRoutes, staticForwardBoundaryLabels, staticBackwardBoundaryLabels);
        } else {
            System.out.printf("[FAIL] %s: %d/%d dual cases failed (%d route candidates, %d strategies)%n",
                    instance.getName(), failedCases, TINY_DUAL_CASES_PER_INSTANCE,
                    allRoutes.size(), TINY_PRICING_STRATEGIES.length);
        }
        return failures;
    }

    private static int checkBackwardDurationDominanceCertificate() {
        PDPTWInstance instance = buildBackwardDurationDominanceInstance();
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> routes = oracle.enumerateAllRoutes();
        int[] expectedRoute = {0, 3, 4, 1, 2, 5};
        double[] requestDuals = {3.5, 41.5};
        int failures = 0;

        for (BidirectionalLabelingSolver.PricingStrategy strategy
                : TINY_PRICING_STRATEGIES) {
            BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, null);
            pricing.setPricingStrategy(strategy);
            pricing.setCuts(Collections.emptyList());
            pricing.setBranchingRules(Collections.emptyList());
            pricing.setDualPrices(requestDuals, 0.0);
            BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
            boolean ok = result.isExhaustive()
                    && result.getTermination()
                        == BidirectionalLabelingSolver.PricingTermination.COMPLETE
                    && result.getRoutes().size() == 1
                    && Arrays.equals(result.getRoutes().get(0).nodes, expectedRoute)
                    && Math.abs(result.getRoutes().get(0).cost - 44.0) <= TINY_TOL
                    && Math.abs(result.getRoutes().get(0).reducedCost + 1.0) <= TINY_TOL;
            if (ok) continue;
            System.out.printf("[FAIL] backward duration dominance %s: exhaustive=%b "
                            + "termination=%s routes=%s%n",
                    strategy, result.isExhaustive(), result.getTermination(),
                    result.getRoutes().stream()
                            .map(route -> Arrays.toString(route.nodes)).toList());
            failures++;
        }

        if (routes.size() != 3
                || oracle.evaluateRoute(new int[]{0, 1, 2, 3, 4, 5}) != null
                || oracle.evaluateRoute(expectedRoute) == null) {
            System.out.printf("[FAIL] backward duration dominance oracle: routes=%d%n",
                    routes.size());
            failures++;
        }
        if (failures == 0) {
            System.out.println("[OK] backward duration dominance certificate: unsafe "
                    + "42-cost suffix rejected, unique negative 44-cost route retained "
                    + "by 7 strategies");
        }
        return failures;
    }

    /**
     * Certify that an arc-reduced heuristic pass is only a column-finding
     * accelerator: it may miss the unique negative route, while the exact
     * unrestricted pass on the same pricing context must recover it. The CG
     * half of the fixture then proves that a failed heuristic pass is followed
     * by exact pricing and cannot change the certified LP objective or bound.
     */
    private static int checkTwoLevelPricingFallbackCertificate() {
        PDPTWInstance pricingInstance = buildBackwardDurationDominanceInstance();
        TinyRouteOracle oracle = new TinyRouteOracle(pricingInstance);
        List<TinyRoute> allRoutes = oracle.enumerateAllRoutes();
        int[] expectedPair = {0, 3, 4, 1, 2, 5};
        double[] requestDuals = {3.5, 41.5};
        long pricingContextVersion = 1701L;

        BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(
                pricingInstance, null);
        pricing.setPricingStrategy(
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL);
        pricing.setCuts(Collections.emptyList());
        pricing.setBranchingRules(Collections.emptyList());
        pricing.setDualPrices(requestDuals, 0.0);
        pricing.setHeuristicIgnoreOpen(true);

        BidirectionalLabelingSolver.PricingResult heuristic = pricing.solvePricing(
                BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED,
                pricingContextVersion, 0);
        BidirectionalLabelingSolver.PricingResult exact = pricing.solvePricing(
                BidirectionalLabelingSolver.PricingPass.EXACT_UNRESTRICTED,
                pricingContextVersion, 0);
        BidirectionalLabelingSolver.PricingStats heuristicStats = heuristic.getStats();
        long negativeOracleRoutes = allRoutes.stream()
                .filter(route -> route.reducedCost(requestDuals, 0.0)
                    < -BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE)
                .count();
        List<Integer> requestNodes = new ArrayList<>();
        for (int request = 0; request < pricingInstance.getNumRequests(); request++) {
            requestNodes.add(pricingInstance.getPickupIndex(request));
            requestNodes.add(pricingInstance.getDeliveryIndex(request));
        }
        int expectedForwardCandidates = 0;
        List<Integer> forwardOrigins = new ArrayList<>(requestNodes);
        forwardOrigins.add(pricingInstance.getStartDepotIndex());
        for (int from : forwardOrigins) {
            for (int to : requestNodes) {
                if (pricingInstance.isFeasibleArc(from, to)) expectedForwardCandidates++;
            }
        }
        int expectedBackwardCandidates = 0;
        List<Integer> backwardDestinations = new ArrayList<>(requestNodes);
        backwardDestinations.add(pricingInstance.getEndDepotIndex());
        for (int to : backwardDestinations) {
            for (int from : requestNodes) {
                if (pricingInstance.isFeasibleArc(from, to)) expectedBackwardCandidates++;
            }
        }
        int expectedMandatoryArcs = 2 * pricingInstance.getNumRequests();
        boolean heuristicRoutesAreSingles = heuristic.getRoutes().stream().allMatch(route -> {
            TinyRoute direct = oracle.evaluateRoute(route.nodes);
            return direct != null && Integer.bitCount(direct.servedMask) <= 1;
        });
        boolean directPassValid = allRoutes.size() == 3
                && negativeOracleRoutes == 1
                && heuristic.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED
                && heuristic.getTermination()
                    == BidirectionalLabelingSolver.PricingTermination.HEURISTIC_COMPLETE
                && !heuristic.isExhaustive()
                && heuristic.getPricingContextVersion() == pricingContextVersion
                && heuristicStats.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED
                && heuristicStats.getPricingContextVersion() == pricingContextVersion
                && heuristicStats.getForwardDominanceMode()
                    == Label.DominanceMode.HEURISTIC_IGNORE_OPEN
                && heuristicStats.getBackwardDominanceMode()
                    == Label.DominanceMode.HEURISTIC_IGNORE_OPEN
                && heuristicStats.getHeuristicArcLimit() == 0
                && heuristicStats.getHeuristicForwardCandidateArcs()
                    == expectedForwardCandidates
                && heuristicStats.getHeuristicBackwardCandidateArcs()
                    == expectedBackwardCandidates
                && heuristicStats.getHeuristicForwardRetainedArcs()
                    == expectedMandatoryArcs
                && heuristicStats.getHeuristicBackwardRetainedArcs()
                    == expectedMandatoryArcs
                && expectedMandatoryArcs < expectedForwardCandidates
                && expectedMandatoryArcs < expectedBackwardCandidates
                && heuristicStats.getHeuristicForwardMaskRejected()
                    + heuristicStats.getHeuristicBackwardMaskRejected() > 0
                && heuristicRoutesAreSingles
                && heuristic.getRoutes().stream()
                    .noneMatch(route -> Arrays.equals(route.nodes, expectedPair))
                && exact.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.EXACT_UNRESTRICTED
                && exact.getTermination()
                    == BidirectionalLabelingSolver.PricingTermination.COMPLETE
                && exact.isExhaustive()
                && exact.getPricingContextVersion() == pricingContextVersion
                && exact.getStats().getPricingContextVersion() == pricingContextVersion
                && exact.getStats().getForwardDominanceMode()
                    == Label.DominanceMode.STRONG
                && exact.getStats().getBackwardDominanceMode()
                    == Label.DominanceMode.STRONG
                && exact.getRoutes().size() == 1
                && Arrays.equals(exact.getRoutes().get(0).nodes, expectedPair)
                && Math.abs(exact.getRoutes().get(0).cost - 44.0) <= TINY_TOL
                && Math.abs(exact.getRoutes().get(0).reducedCost + 1.0) <= TINY_TOL;

        PDPTWInstance cgInstance = withVehicleCount(
                pricingInstance, 2, "tiny-two-level-pricing-cg");
        pdp.colgen.ColumnGenerationSolver exactOnly = configuredTinyCg(cgInstance);
        exactOnly.setEnableHeuristicPricing(false);
        pdp.colgen.ColumnGenerationSolver.CGResult exactOnlyResult = exactOnly.solve();

        pdp.colgen.ColumnGenerationSolver twoLevel = configuredTinyCg(cgInstance);
        twoLevel.setEnableHeuristicPricing(true);
        twoLevel.setHeuristicArcLimit(0);
        twoLevel.setHeuristicIgnoreOpen(true);
        pdp.colgen.ColumnGenerationSolver.CGResult twoLevelResult = twoLevel.solve();
        BidirectionalLabelingSolver.PricingResult lastExact =
                twoLevelResult.getLastPricingResult();
        BidirectionalLabelingSolver.PricingResult lastHeuristic =
                twoLevelResult.getLastHeuristicPricingResult();
        pdp.colgen.ColumnGenerationSolver.PricingAggregate exactAggregate =
                twoLevelResult.getPricingAggregate();
        boolean pairInserted = twoLevelResult.getColumns().stream()
                .filter(column -> !column.isArtificial())
                .anyMatch(column -> Arrays.equals(column.getNodeSequence(), expectedPair));
        String exactOnlyAggregateViolation = pricingAggregateViolation(exactOnlyResult);
        String twoLevelAggregateViolation = pricingAggregateViolation(twoLevelResult);
        boolean cgFallbackValid = exactOnlyResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                && twoLevelResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                && exactOnlyResult.isLowerBoundProven()
                && twoLevelResult.isLowerBoundProven()
                && exactOnlyResult.hasCurrentRmpSolution()
                && twoLevelResult.hasCurrentRmpSolution()
                && Math.abs(exactOnlyResult.getObjectiveValue()
                    - twoLevelResult.getObjectiveValue()) <= TINY_TOL
                && Math.abs(exactOnlyResult.getLowerBoundValue()
                    - twoLevelResult.getLowerBoundValue()) <= TINY_TOL
                && Math.abs(twoLevelResult.getObjectiveValue() - 44.0) <= TINY_TOL
                && pairInserted
                && twoLevelResult.getHeuristicPricingCalls() > 0
                && twoLevelResult.getHeuristicGeneratedColumns() == 0
                && twoLevelResult.getHeuristicDuplicateColumns() == 0
                && twoLevelResult.getTotalGeneratedColumns()
                    == exactAggregate.getGeneratedColumns()
                && "HEURISTIC_IGNORE_OPEN".equals(
                    exactAggregate.getHeuristicForwardDominanceMode())
                && "HEURISTIC_IGNORE_OPEN".equals(
                    exactAggregate.getHeuristicBackwardDominanceMode())
                && "TAILORED".equals(exactAggregate.getHeuristicSrDominanceMode())
                && lastHeuristic != null
                && lastHeuristic.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED
                && lastHeuristic.getTermination()
                    == BidirectionalLabelingSolver.PricingTermination.HEURISTIC_COMPLETE
                && !lastHeuristic.isExhaustive()
                 && lastHeuristic.getStats().getHeuristicArcLimit() == 0
                 && lastHeuristic.getStats().getForwardDominanceMode()
                     == Label.DominanceMode.HEURISTIC_IGNORE_OPEN
                 && lastHeuristic.getStats().getBackwardDominanceMode()
                     == Label.DominanceMode.HEURISTIC_IGNORE_OPEN
                 && lastHeuristic.getRoutes().stream().allMatch(route -> {
                    TinyRoute direct = oracle.evaluateRoute(route.nodes);
                    return direct != null && Integer.bitCount(direct.servedMask) <= 1;
                })
                && lastExact != null
                && lastExact.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.EXACT_UNRESTRICTED
                && lastExact.getTermination()
                    == BidirectionalLabelingSolver.PricingTermination.COMPLETE
                && lastExact.isExhaustive()
                && lastExact.getPricingContextVersion() == twoLevelResult.getModelVersion()
                 && lastExact.getStats().getPricingContextVersion()
                     == twoLevelResult.getSolvedVersion()
                 && lastExact.getStats().getForwardDominanceMode()
                     == Label.DominanceMode.STRONG
                 && lastExact.getStats().getBackwardDominanceMode()
                     == Label.DominanceMode.STRONG
                 && twoLevelResult.getModelVersion() == twoLevelResult.getSolvedVersion()
                && twoLevelResult.getPricingCalls() == exactAggregate.getPricingCalls()
                && twoLevelResult.getPricingCalls() == exactOnlyResult.getPricingCalls()
                && exactAggregate.getExhaustiveCalls() == exactAggregate.getPricingCalls()
                && exactAggregate.getLimitedCalls() == 0
                && exactOnlyAggregateViolation == null
                && twoLevelAggregateViolation == null;

        String oldMaxIterations = System.getProperty("pdp.cg.maxIterations");
        pdp.colgen.ColumnGenerationSolver.CGResult exactLimitedResult;
        pdp.colgen.ColumnGenerationSolver.CGResult heuristicLimitedResult;
        try {
            System.setProperty("pdp.cg.maxIterations", "1");
            pdp.colgen.ColumnGenerationSolver exactLimited = configuredTinyCg(cgInstance);
            exactLimited.setEnableHeuristicPricing(false);
            exactLimitedResult = exactLimited.solve();

            pdp.colgen.ColumnGenerationSolver heuristicLimited = configuredTinyCg(cgInstance);
            heuristicLimited.setEnableHeuristicPricing(true);
            heuristicLimited.setHeuristicArcLimit(20);
            heuristicLimited.setHeuristicIgnoreOpen(true);
            heuristicLimitedResult = heuristicLimited.solve();
        } finally {
            if (oldMaxIterations == null) System.clearProperty("pdp.cg.maxIterations");
            else System.setProperty("pdp.cg.maxIterations", oldMaxIterations);
        }
        boolean snapshotsInvalidatedAfterInsertion = exactLimitedResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.ITERATION_LIMIT
                && exactLimitedResult.hasCurrentRmpSolution()
                && exactLimitedResult.getModelVersion() == exactLimitedResult.getSolvedVersion()
                && exactLimitedResult.getLastPricingResult() == null
                && exactLimitedResult.getLastHeuristicPricingResult() == null
                && exactLimitedResult.getPricingCalls() == 1
                && exactLimitedResult.getGeneratedColumns() > 0
                && !exactLimitedResult.isLowerBoundProven()
                && heuristicLimitedResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.ITERATION_LIMIT
                && heuristicLimitedResult.hasCurrentRmpSolution()
                && heuristicLimitedResult.getModelVersion()
                    == heuristicLimitedResult.getSolvedVersion()
                && heuristicLimitedResult.getLastPricingResult() == null
                && heuristicLimitedResult.getLastHeuristicPricingResult() == null
                && heuristicLimitedResult.getPricingCalls() == 0
                && heuristicLimitedResult.getHeuristicPricingCalls() == 1
                && heuristicLimitedResult.getGeneratedColumns() == 0
                && heuristicLimitedResult.getHeuristicGeneratedColumns() > 0
                && !heuristicLimitedResult.isLowerBoundProven();

        int failures = 0;
        if (!directPassValid) {
            System.out.printf("[FAIL] two-level direct pricing: oracle=%d/%d "
                            + "heuristic=%s/%s/exhaustive=%b routes=%s "
                            + "arcs=%d/%d,%d/%d rejected=%d exact=%s/%s routes=%s%n",
                    negativeOracleRoutes, allRoutes.size(), heuristic.getPricingPass(),
                    heuristic.getTermination(), heuristic.isExhaustive(),
                    heuristic.getRoutes().stream()
                            .map(route -> Arrays.toString(route.nodes)).toList(),
                    heuristicStats.getHeuristicForwardRetainedArcs(),
                    heuristicStats.getHeuristicForwardCandidateArcs(),
                    heuristicStats.getHeuristicBackwardRetainedArcs(),
                    heuristicStats.getHeuristicBackwardCandidateArcs(),
                    heuristicStats.getHeuristicForwardMaskRejected()
                        + heuristicStats.getHeuristicBackwardMaskRejected(),
                    exact.getPricingPass(), exact.getTermination(),
                    exact.getRoutes().stream()
                            .map(route -> Arrays.toString(route.nodes)).toList());
            failures++;
        }
        if (!cgFallbackValid) {
            System.out.printf("[FAIL] two-level CG fallback: exactOnly=%s/%.9f/%.9f "
                            + "twoLevel=%s/%.9f/%.9f versions=%d/%d "
                            + "calls=%d+%d generated=%d+%d duplicateH=%d pair=%b "
                            + "aggregate=%s/%s%n",
                    exactOnlyResult.getStatus(), exactOnlyResult.getObjectiveValue(),
                    exactOnlyResult.getLowerBoundValue(), twoLevelResult.getStatus(),
                    twoLevelResult.getObjectiveValue(), twoLevelResult.getLowerBoundValue(),
                    twoLevelResult.getModelVersion(), twoLevelResult.getSolvedVersion(),
                    twoLevelResult.getPricingCalls(),
                    twoLevelResult.getHeuristicPricingCalls(),
                    exactAggregate.getGeneratedColumns(),
                    twoLevelResult.getHeuristicGeneratedColumns(),
                    twoLevelResult.getHeuristicDuplicateColumns(), pairInserted,
                    exactOnlyAggregateViolation, twoLevelAggregateViolation);
            failures++;
        }
        if (!snapshotsInvalidatedAfterInsertion) {
            System.out.printf("[FAIL] two-level pricing snapshot invalidation: exact=%s "
                            + "versions=%d/%d last=%s heuristic=%s versions=%d/%d "
                            + "last=%s/%s calls=%d+%d generated=%d+%d%n",
                    exactLimitedResult.getStatus(), exactLimitedResult.getModelVersion(),
                    exactLimitedResult.getSolvedVersion(),
                    exactLimitedResult.getLastPricingResult(),
                    heuristicLimitedResult.getStatus(), heuristicLimitedResult.getModelVersion(),
                    heuristicLimitedResult.getSolvedVersion(),
                    heuristicLimitedResult.getLastPricingResult(),
                    heuristicLimitedResult.getLastHeuristicPricingResult(),
                    heuristicLimitedResult.getPricingCalls(),
                    heuristicLimitedResult.getHeuristicPricingCalls(),
                    heuristicLimitedResult.getGeneratedColumns(),
                    heuristicLimitedResult.getHeuristicGeneratedColumns());
            failures++;
        }
        if (failures == 0) {
            System.out.printf("[OK] two-level pricing fallback: K=0 retained=%d/%d,%d/%d "
                            + "rejected=%d; exact recovered unique rc=-1 pair; "
                            + "CG objective=%.1f exactCalls=%d heuristicCalls=%d; "
                            + "stale snapshots cleared after insertions%n",
                    heuristicStats.getHeuristicForwardRetainedArcs(),
                    heuristicStats.getHeuristicForwardCandidateArcs(),
                    heuristicStats.getHeuristicBackwardRetainedArcs(),
                    heuristicStats.getHeuristicBackwardCandidateArcs(),
                    heuristicStats.getHeuristicForwardMaskRejected()
                        + heuristicStats.getHeuristicBackwardMaskRejected(),
                    twoLevelResult.getObjectiveValue(), twoLevelResult.getPricingCalls(),
                    twoLevelResult.getHeuristicPricingCalls());
        }
        return failures;
    }

    private static int checkIgnoreOpenPricingAbCertificate() {
        PDPTWInstance instance = buildWideThreeRequestInstance();
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> routes = oracle.enumerateAllRoutes();
        double[] requestDuals = {7.0, 7.0, 7.0};
        double oracleMinimum = routes.stream()
                .mapToDouble(route -> route.reducedCost(requestDuals, 0.0))
                .min().orElse(Double.POSITIVE_INFINITY);

        BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, null);
        pricing.setPricingStrategy(
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL);
        pricing.setCuts(Collections.emptyList());
        pricing.setBranchingRules(Collections.emptyList());
        pricing.setDualPrices(requestDuals, 0.0);

        pricing.setHeuristicIgnoreOpen(false);
        BidirectionalLabelingSolver.PricingResult baseline = pricing.solvePricing(
                BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED,
                1801L, Integer.MAX_VALUE);
        pricing.setHeuristicIgnoreOpen(true);
        BidirectionalLabelingSolver.PricingResult ignoreOpen = pricing.solvePricing(
                BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED,
                1801L, Integer.MAX_VALUE);
        BidirectionalLabelingSolver.PricingResult exact = pricing.solvePricing(
                BidirectionalLabelingSolver.PricingPass.EXACT_UNRESTRICTED,
                1801L, 0);

        double exactMinimum = exact.getBestReducedCost();
        long baselineDominated = baseline.getStats().getForwardLabelsDominated()
                + baseline.getStats().getBackwardLabelsDominated();
        long ignoreOpenDominated = ignoreOpen.getStats().getForwardLabelsDominated()
                + ignoreOpen.getStats().getBackwardLabelsDominated();
        long baselineCreated = baseline.getStats().getForwardLabelsCreated()
                + baseline.getStats().getBackwardLabelsCreated();
        long ignoreOpenCreated = ignoreOpen.getStats().getForwardLabelsCreated()
                + ignoreOpen.getStats().getBackwardLabelsCreated();
        boolean ok = baseline.getStats().getForwardDominanceMode()
                    == Label.DominanceMode.STRONG
                && baseline.getStats().getBackwardDominanceMode()
                    == Label.DominanceMode.STRONG
                && baseline.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED
                && baseline.getTermination()
                    == BidirectionalLabelingSolver.PricingTermination.HEURISTIC_COMPLETE
                && !baseline.isExhaustive()
                && baseline.getPricingContextVersion() == 1801L
                && ignoreOpen.getStats().getForwardDominanceMode()
                    == Label.DominanceMode.HEURISTIC_IGNORE_OPEN
                && ignoreOpen.getStats().getBackwardDominanceMode()
                    == Label.DominanceMode.HEURISTIC_IGNORE_OPEN
                && ignoreOpen.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.HEURISTIC_ARC_REDUCED
                && ignoreOpen.getTermination()
                    == BidirectionalLabelingSolver.PricingTermination.HEURISTIC_COMPLETE
                && !ignoreOpen.isExhaustive()
                && ignoreOpen.getPricingContextVersion() == 1801L
                && ignoreOpenDominated > 0
                && ignoreOpenCreated < baselineCreated
                && exact.isExhaustive()
                && exact.getPricingPass()
                    == BidirectionalLabelingSolver.PricingPass.EXACT_UNRESTRICTED
                && exact.getTermination()
                    == BidirectionalLabelingSolver.PricingTermination.COMPLETE
                && exact.getPricingContextVersion() == 1801L
                && exact.getStats().getForwardDominanceMode()
                    == Label.DominanceMode.STRONG
                && exact.getStats().getBackwardDominanceMode()
                    == Label.DominanceMode.STRONG
                && Math.abs(exactMinimum - oracleMinimum) <= TINY_TOL;
        if (ok) {
            System.out.printf("[OK] ignore-open pricing A/B: labelsCreated=%d->%d, "
                            + "ignoreOpenDominated=%d, exact minRC=%.9f matches oracle%n",
                    baselineCreated, ignoreOpenCreated, ignoreOpenDominated, exactMinimum);
            return 0;
        }
        System.out.printf("[FAIL] ignore-open pricing A/B: modes=%s/%s -> %s/%s "
                        + "labelsCreated=%d->%d dominated=%d->%d "
                        + "exact=%s/%s minRC=%.9f oracle=%.9f%n",
                baseline.getStats().getForwardDominanceMode(),
                baseline.getStats().getBackwardDominanceMode(),
                ignoreOpen.getStats().getForwardDominanceMode(),
                ignoreOpen.getStats().getBackwardDominanceMode(),
                baselineCreated, ignoreOpenCreated,
                baselineDominated, ignoreOpenDominated,
                exact.getTermination(), exact.isExhaustive(), exactMinimum, oracleMinimum);
        return 1;
    }

    private static double[] fixedRequestDuals(int numRequests, int caseId) {
        double[] duals = new double[numRequests];
        if (caseId == 0) return duals;
        for (int r = 0; r < numRequests; r++) {
            int pattern = (caseId * 7 + r * 5) % 19;
            duals[r] = 2.0 + pattern;
            if ((caseId + r) % 5 == 0) duals[r] = 0.5;
        }
        return duals;
    }

    private static int checkTinyColumnGenerationCertification(PDPTWInstance instance) {
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> routes = oracle.enumerateAllRoutes();

        pdp.colgen.MasterProblem completeMaster = new pdp.colgen.MasterProblem(instance);
        int columnId = 0;
        for (TinyRoute route : routes) {
            completeMaster.addColumn(new pdp.colgen.Column(
                    columnId++, route.nodes, route.cost, 0.0, instance));
        }
        double expectedObjective = completeMaster.solve();

        int failures = 0;
        for (BidirectionalLabelingSolver.PricingStrategy strategy : TINY_PRICING_STRATEGIES) {
            pdp.colgen.ColumnGenerationSolver cg = new pdp.colgen.ColumnGenerationSolver(instance);
            cg.setCutManager(null);
            cg.setEnableCuts(false);
            cg.setUseNGRoutes(false);
            cg.setBranchingRules(Collections.emptyList());
            cg.setPricingStrategy(strategy);
            pdp.colgen.ColumnGenerationSolver.CGResult result = cg.solve();
            double expectedCertifiedBound = result.getObjectiveValue()
                    - instance.getNumVehicles()
                    * BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE;
            String aggregateViolation = pricingAggregateViolation(result);

            boolean ok = Double.isFinite(expectedObjective)
                    && result.getStatus() == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                    && result.isLowerBoundProven()
                    && result.hasCurrentRmpSolution()
                    && result.getPositiveArtificialMass() <= TINY_TOL
                    && result.getLastPricingResult() != null
                    && result.getLastPricingResult().getStats().getPricingStrategy() == strategy
                    && Math.abs(expectedObjective - result.getObjectiveValue()) <= TINY_TOL
                    && Math.abs(expectedCertifiedBound - result.getLowerBoundValue()) <= TINY_TOL
                    && result.getLowerBoundValue() <= expectedObjective + TINY_TOL
                    && aggregateViolation == null
                    && result.getPricingAggregate().getGeneratedColumns()
                        + result.getPricingAggregate().getDuplicateColumns()
                        == result.getPricingAggregate().getRoutesReturned()
                    && result.getPricingAggregate().getPricingStrategy()
                        .equals(strategy.name())
                    && !result.getPricingAggregate().isNgEffective()
                    && result.getPricingAggregate().getActiveSrRows() == 0
                    && result.getPricingAggregate().getActiveRobustRows() == 0;
            if (ok) {
                System.out.printf("[OK] tiny CG certificate %s: full-master=%.9f cg=%.9f "
                                + "certifiedLB=%.9f version=%d/%d%n",
                        strategy, expectedObjective, result.getObjectiveValue(),
                        result.getLowerBoundValue(), result.getModelVersion(),
                        result.getSolvedVersion());
            } else {
                System.out.printf("[FAIL] tiny CG certificate %s: expected=%.12f actual=%.12f "
                                + "lowerBound=%.12f status=%s proven=%b current=%b "
                                + "artificialMass=%.9g%n",
                        strategy, expectedObjective, result.getObjectiveValue(),
                        result.getLowerBoundValue(), result.getStatus(),
                        result.isLowerBoundProven(), result.hasCurrentRmpSolution(),
                        result.getPositiveArtificialMass());
                if (aggregateViolation != null) {
                    System.out.printf("[FAIL] tiny CG aggregate: %s%n", aggregateViolation);
                }
                failures++;
            }
        }
        completeMaster.dispose();
        return failures;
    }

    private static int checkPaperStatsOutputContract(PDPTWInstance instance) {
        PDPTWSolver solver = new PDPTWSolver(instance);
        solver.setEnableBranchAndPrice(false);
        solver.setEnableCuts(false);
        solver.setEnableRobustCuts(false);
        solver.setEnableNGRoutes(false);
        Solution solution = solver.solve();
        pdp.colgen.ColumnGenerationSolver.CGResult cg = solver.getLastCGResult();
        List<Solution.ExperimentStatsRow> rows = solution.getExperimentStats();
        String violation = paperStatsRowsViolation(rows, 2);
        String heuristicViolation = paperHeuristicStatsRowsViolation(rows, 2);
        boolean ok = cg != null
                && violation == null
                && heuristicViolation == null
                && "node".equals(rows.get(0).getScope())
                && Integer.valueOf(0).equals(rows.get(0).getNodeId())
                && "tree".equals(rows.get(1).getScope())
                && rows.get(1).getNodeId() == null
                && rows.get(0).getPeakColumnPool() == cg.getColumns().size()
                && rows.get(1).getPeakColumnPool() == cg.getColumns().size()
                && samePricingAggregate(rows.get(0).getPricingAggregate(),
                    cg.getPricingAggregate())
                && samePricingAggregate(rows.get(1).getPricingAggregate(),
                    cg.getPricingAggregate());
        String rendered = solution.toString();
        for (Solution.ExperimentStatsRow row : rows) {
            ok &= rendered.contains(row.toPaperStatsLine());
            ok &= rendered.contains(row.toPaperHeuristicStatsLine());
        }
        ok &= rows.get(1).toPaperStatsLine().contains(",exhaustive=true,");
        String quotedInstanceLine = Solution.ExperimentStatsRow.fromCgNode(
                "tiny,quoted", cg).toPaperStatsLine();
        String quotedHeuristicLine = Solution.ExperimentStatsRow.fromCgNode(
                "tiny,quoted", cg).toPaperHeuristicStatsLine();
        ok &= quotedInstanceLine.contains(",\"instance=tiny,quoted\"");
        ok &= quotedHeuristicLine.contains(",\"instance=tiny,quoted\"");
        String oldMaxLabels = System.getProperty("pdp.pricing.maxLabels");
        boolean incompleteIncumbentSuppressed;
        try {
            System.setProperty("pdp.pricing.maxLabels", "1");
            PDPTWSolver limitedSolver = new PDPTWSolver(withVehicleCount(
                    instance, 1, instance.getName() + "-limited-stats"));
            limitedSolver.setEnableBranchAndPrice(false);
            limitedSolver.setEnableCuts(false);
            limitedSolver.setEnableRobustCuts(false);
            limitedSolver.setEnableNGRoutes(false);
            Solution limitedSolution = limitedSolver.solve();
            List<Solution.ExperimentStatsRow> limitedRows =
                    limitedSolution.getExperimentStats();
            incompleteIncumbentSuppressed = limitedRows.size() == 2
                    && !limitedSolution.isFeasible()
                    && limitedRows.get(1).toPaperStatsLine()
                        .contains(",incumbentObjective=NA,");
        } finally {
            if (oldMaxLabels == null) {
                System.clearProperty("pdp.pricing.maxLabels");
            } else {
                System.setProperty("pdp.pricing.maxLabels", oldMaxLabels);
            }
        }
        ok &= incompleteIncumbentSuppressed;
        if (!ok) {
            System.out.printf("[FAIL] paper stats LP contract: rows=%d "
                            + "exactViolation=%s heuristicViolation=%s%n",
                    rows.size(), violation, heuristicViolation);
            return 1;
        }
        System.out.printf("[OK] paper stats LP contract: %d paired fixed-schema rows, "
                        + "exactCalls=%d heuristicCalls=%d generated=%d peakPool=%d%n",
                rows.size(), cg.getPricingAggregate().getPricingCalls(),
                cg.getPricingAggregate().getHeuristicPricingCalls(),
                cg.getGeneratedColumns(), cg.getColumns().size());
        return 0;
    }

    private static String paperStatsRowsViolation(
            List<Solution.ExperimentStatsRow> rows, int expectedRows) {
        if (rows == null || rows.size() != expectedRows) {
            return "row count";
        }
        String[] keys = {
                "schemaVersion", "scope", "instance", "nodeId", "depth",
                "strategy", "forwardDominance", "backwardDominance",
                "srDominance", "cutsEnabled", "ngEffective", "treeStatus",
                "nodeStatus", "cgStatus", "cgIterations", "pricingCalls",
                "phaseOneCalls", "phaseTwoCalls", "exhaustiveCalls",
                "limitedCalls", "pricingTermination",
                "primaryTerminationCounts", "triggeredLimitCounts",
                "generatedColumns", "duplicateColumns", "peakColumnPool",
                "labelsCreated", "forwardLabelsCreated", "backwardLabelsCreated",
                "labelsProcessed", "forwardLabelsProcessed",
                "backwardLabelsProcessed", "labelsDominated",
                "forwardLabelsDominated", "backwardLabelsDominated",
                "labelsRejected", "labelsRetired", "inactiveLabelsSkipped",
                "mergePairsChecked", "forwardTimeMs", "backwardTimeMs",
                "mergeTimeMs", "pricingTimeMs", "negativeRoutes",
                "routesReturned", "srRowsAdded", "robustRowsAdded",
                "rciRowsAdded", "twoPathRowsAdded", "activeSrRows",
                "activeRobustRows", "activeRciRows", "activeTwoPathRows",
                "activeOtherRobustRows", "activeBranchRows", "exhaustive",
                "maxBaseArtificialMass", "maxRobustArtificialMass",
                "maxBranchArtificialMass", "maxArtificialMass", "rmpObjective",
                "incumbentObjective", "lowerBound", "elapsedSeconds"
        };
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            Solution.ExperimentStatsRow row = rows.get(rowIndex);
            if (row == null || row.getPricingAggregate() == null) {
                return "null row or aggregate";
            }
            String line = row.toPaperStatsLine();
            if (!line.startsWith("PAPER_STATS,")
                    || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                return "invalid line prefix or embedded newline";
            }
            if (countCsvFields(line) != keys.length + 1) {
                return "PAPER_STATS field count changed from " + keys.length;
            }
            int cursor = "PAPER_STATS".length();
            for (String key : keys) {
                String marker = "," + key + "=";
                int index = line.indexOf(marker, cursor);
                if (index < cursor || line.indexOf(marker, index + 1) >= 0) {
                    return "missing, duplicated or reordered key " + key;
                }
                cursor = index + marker.length();
            }
            if (rowIndex < rows.size() - 1 && !"node".equals(row.getScope())) {
                return "non-final row is not node scope";
            }
        }
        Solution.ExperimentStatsRow last = rows.get(rows.size() - 1);
        if (!"tree".equals(last.getScope())
                || last.getNodeId() != null || last.getDepth() != null) {
            return "final row is not a tree aggregate";
        }
        return null;
    }

    private static String paperHeuristicStatsRowsViolation(
            List<Solution.ExperimentStatsRow> rows, int expectedRows) {
        if (rows == null || rows.size() != expectedRows) {
            return "row count";
        }
        String[] keys = {
                "schemaVersion", "scope", "instance", "nodeId", "depth",
                "enabled", "arcLimit", "forwardDominance", "backwardDominance",
                "srDominance", "pricingCalls", "exhaustiveCalls",
                "nonExhaustiveCalls", "primaryTerminationCounts",
                "triggeredLimitCounts", "generatedColumns", "duplicateColumns",
                "negativeRoutes", "routesReturned", "labelsCreated",
                "forwardLabelsCreated", "backwardLabelsCreated",
                "labelsProcessed", "forwardLabelsProcessed",
                "backwardLabelsProcessed", "labelsDominated",
                "forwardLabelsDominated", "backwardLabelsDominated",
                "mergePairsChecked", "forwardTimeMs", "backwardTimeMs",
                "mergeTimeMs", "pricingTimeMs", "forwardCandidateArcs",
                "forwardRetainedArcs", "backwardCandidateArcs",
                "backwardRetainedArcs", "forwardMaskRejected",
                "backwardMaskRejected"
        };
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            Solution.ExperimentStatsRow row = rows.get(rowIndex);
            if (row == null || row.getPricingAggregate() == null) {
                return "null row or aggregate";
            }
            String line = row.toPaperHeuristicStatsLine();
            if (!line.startsWith("PAPER_HEURISTIC_STATS,")
                    || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                return "invalid line prefix or embedded newline";
            }
            if (!line.startsWith("PAPER_HEURISTIC_STATS,schemaVersion=2,")) {
                return "unexpected heuristic stats schema version";
            }
            if (countCsvFields(line) != keys.length + 1) {
                return "PAPER_HEURISTIC_STATS field count changed from " + keys.length;
            }
            int cursor = "PAPER_HEURISTIC_STATS".length();
            for (String key : keys) {
                String marker = "," + key + "=";
                int index = line.indexOf(marker, cursor);
                if (index < cursor || line.indexOf(marker, index + 1) >= 0) {
                    return "missing, duplicated or reordered key " + key;
                }
                cursor = index + marker.length();
            }
            if (rowIndex < rows.size() - 1 && !"node".equals(row.getScope())) {
                return "non-final row is not node scope";
            }
        }
        Solution.ExperimentStatsRow last = rows.get(rows.size() - 1);
        if (!"tree".equals(last.getScope())
                || last.getNodeId() != null || last.getDepth() != null) {
            return "final row is not a tree aggregate";
        }
        return null;
    }

    private static int countCsvFields(String line) {
        int fields = 1;
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (ch == ',' && !quoted) {
                fields++;
            }
        }
        return quoted ? -1 : fields;
    }

    /**
     * Validate the accounting contract of one column-generation solve.
     * Returns a short diagnostic instead of throwing so tiny certificates
     * identify the first broken invariant.
     */
    private static String pricingAggregateViolation(
            pdp.colgen.ColumnGenerationSolver.CGResult result) {
        if (result == null || result.getPricingAggregate() == null) {
            return "missing pricing aggregate";
        }
        pdp.colgen.ColumnGenerationSolver.PricingAggregate a =
                result.getPricingAggregate();
        if (result.getPricingCalls() != a.getPricingCalls()) {
            return String.format(Locale.ROOT, "pricingCalls=%d/%d",
                    result.getPricingCalls(), a.getPricingCalls());
        }
        return pricingAggregateViolation(a);
    }

    private static String pricingAggregateViolation(
            pdp.colgen.ColumnGenerationSolver.PricingAggregate a) {
        if (a == null) return "missing pricing aggregate";
        if (a.getPricingCalls() < 0 || a.getPhaseOneCalls() < 0
                || a.getPhaseTwoCalls() < 0 || a.getExhaustiveCalls() < 0
                || a.getLimitedCalls() < 0) {
            return "negative pricing call counter";
        }
        if (a.getPhaseOneCalls() + a.getPhaseTwoCalls() != a.getPricingCalls()) {
            return "phase-I/II calls do not sum to pricing calls";
        }
        if (a.getExhaustiveCalls() + a.getLimitedCalls() != a.getPricingCalls()) {
            return "exhaustive/limited calls do not sum to pricing calls";
        }
        long primaryTotal = 0;
        for (Map.Entry<BidirectionalLabelingSolver.PricingTermination, Integer> e
                : a.getPrimaryTerminationCounts().entrySet()) {
            if (e.getValue() == null || e.getValue() < 0) {
                return "negative primary termination bucket";
            }
            primaryTotal += e.getValue();
        }
        if (primaryTotal != a.getPricingCalls()) {
            return String.format(Locale.ROOT, "termination buckets=%d/%d",
                    primaryTotal, a.getPricingCalls());
        }
        long complete = a.getPrimaryTerminationCounts().getOrDefault(
                BidirectionalLabelingSolver.PricingTermination.COMPLETE, 0);
        if (complete != a.getExhaustiveCalls()) {
            return String.format(Locale.ROOT, "COMPLETE=%d exhaustive=%d",
                    complete, a.getExhaustiveCalls());
        }
        if (a.getRoutesReturned() > a.getNegativeRoutesFound()) {
            return "returned routes exceed found routes";
        }
        if (a.getGeneratedColumns() < 0 || a.getDuplicateColumns() < 0
                || a.getGeneratedColumns() + a.getDuplicateColumns()
                    > a.getRoutesReturned()) {
            return "generated/duplicate column accounting exceeds returned routes";
        }
        if (a.getForwardLabelsCreated()
                != a.getForwardLabelsAccepted() + a.getForwardLabelsRejected()) {
            return "forward created != accepted + rejected";
        }
        if (a.getBackwardLabelsCreated()
                != a.getBackwardLabelsAccepted() + a.getBackwardLabelsRejected()) {
            return "backward created != accepted + rejected";
        }
        if (a.getForwardLabelsDominated()
                != a.getForwardLabelsRejected() + a.getForwardLabelsRetired()) {
            return "forward dominated != rejected + retired";
        }
        if (a.getBackwardLabelsDominated()
                != a.getBackwardLabelsRejected() + a.getBackwardLabelsRetired()) {
            return "backward dominated != rejected + retired";
        }
        if (a.getForwardLabelsRetired() > a.getForwardLabelsAccepted()
                || a.getBackwardLabelsRetired() > a.getBackwardLabelsAccepted()) {
            return "retired labels exceed accepted labels";
        }
        if (a.getForwardLabelsProcessed() + a.getForwardInactiveLabelsSkipped()
                > a.getForwardLabelsAccepted()
                || a.getBackwardLabelsProcessed()
                    + a.getBackwardInactiveLabelsSkipped()
                    > a.getBackwardLabelsAccepted()) {
            return "processed + inactive labels exceed accepted labels";
        }
        for (Map.Entry<BidirectionalLabelingSolver.PricingTermination, Integer> e
                : a.getTriggeredLimitCounts().entrySet()) {
            if (e.getValue() == null || e.getValue() < 0
                    || e.getValue() > a.getLimitedCalls()) {
                return "invalid triggered-limit bucket";
            }
        }
        return heuristicPricingAggregateViolation(a);
    }

    private static String heuristicPricingAggregateViolation(
            pdp.colgen.ColumnGenerationSolver.PricingAggregate a) {
        long[] counters = {
                a.getHeuristicPricingCalls(), a.getHeuristicExhaustiveCalls(),
                a.getHeuristicLimitedCalls(), a.getHeuristicLabelsCreated(),
                a.getHeuristicLabelsProcessed(), a.getHeuristicLabelsDominated(),
                a.getHeuristicMergePairsChecked(), a.getHeuristicForwardTimeMs(),
                a.getHeuristicBackwardTimeMs(), a.getHeuristicMergeTimeMs(),
                a.getHeuristicNegativeRoutesFound(), a.getHeuristicRoutesReturned(),
                a.getHeuristicGeneratedColumns(), a.getHeuristicDuplicateColumns(),
                a.getHeuristicForwardCandidateArcs(),
                a.getHeuristicForwardRetainedArcs(),
                a.getHeuristicBackwardCandidateArcs(),
                a.getHeuristicBackwardRetainedArcs(),
                a.getHeuristicForwardMaskRejected(),
                a.getHeuristicBackwardMaskRejected()
        };
        for (long counter : counters) {
            if (counter < 0) return "negative heuristic pricing counter";
        }
        if (a.getHeuristicExhaustiveCalls() + a.getHeuristicLimitedCalls()
                != a.getHeuristicPricingCalls()) {
            return "heuristic exhaustive/non-exhaustive calls do not sum to calls";
        }
        if (a.getHeuristicExhaustiveCalls() != 0) {
            return "heuristic pricing was recorded as exhaustive";
        }
        boolean noHeuristicCalls = a.getHeuristicPricingCalls() == 0;
        boolean noHeuristicModes = "NONE".equals(a.getHeuristicForwardDominanceMode())
                && "NONE".equals(a.getHeuristicBackwardDominanceMode())
                && "NONE".equals(a.getHeuristicSrDominanceMode());
        if (noHeuristicCalls != noHeuristicModes) {
            return "heuristic dominance modes do not match pricing-call presence";
        }
        long primaryTotal = 0;
        for (Map.Entry<BidirectionalLabelingSolver.PricingTermination, Integer> e
                : a.getHeuristicPrimaryTerminationCounts().entrySet()) {
            if (e.getValue() == null || e.getValue() < 0) {
                return "negative heuristic primary termination bucket";
            }
            primaryTotal += e.getValue();
        }
        if (primaryTotal != a.getHeuristicPricingCalls()) {
            return String.format(Locale.ROOT,
                    "heuristic termination buckets=%d/%d",
                    primaryTotal, a.getHeuristicPricingCalls());
        }
        for (Map.Entry<BidirectionalLabelingSolver.PricingTermination, Integer> e
                : a.getHeuristicTriggeredLimitCounts().entrySet()) {
            if (e.getValue() == null || e.getValue() < 0
                    || e.getValue() > a.getHeuristicPricingCalls()) {
                return "invalid heuristic triggered-limit bucket";
            }
        }
        if (a.getHeuristicRoutesReturned() > a.getHeuristicNegativeRoutesFound()) {
            return "heuristic returned routes exceed found routes";
        }
        if (a.getHeuristicGeneratedColumns() + a.getHeuristicDuplicateColumns()
                > a.getHeuristicRoutesReturned()) {
            return "heuristic generated/duplicate columns exceed returned routes";
        }
        if (a.getHeuristicForwardRetainedArcs()
                    > a.getHeuristicForwardCandidateArcs()
                || a.getHeuristicBackwardRetainedArcs()
                    > a.getHeuristicBackwardCandidateArcs()) {
            return "heuristic retained arcs exceed candidate arcs";
        }
        return null;
    }

    private static String treePricingAggregateViolation(
            BranchAndPrice.BranchAndPriceResult result) {
        if (result == null) return "missing B&P result";
        String violation = pricingAggregateViolation(result.getPricingAggregate());
        if (violation != null) return "tree aggregate: " + violation;
        if (result.getNodeRuns().size() != result.getExploredNodes()) {
            return String.format(Locale.ROOT, "node runs=%d explored=%d",
                    result.getNodeRuns().size(), result.getExploredNodes());
        }
        int iterations = 0;
        int peakColumnPool = 0;
        pdp.colgen.ColumnGenerationSolver.PricingAggregate summed =
                pdp.colgen.ColumnGenerationSolver.PricingAggregate.empty();
        for (BranchAndPrice.NodeRunStats node : result.getNodeRuns()) {
            violation = pricingAggregateViolation(node.pricingAggregate());
            if (violation != null) {
                return "node " + node.nodeId() + ": " + violation;
            }
            if (node.pricingAggregate().getPricingCalls() > node.iterations()) {
                return "node pricing calls exceed CG iterations";
            }
            iterations += node.iterations();
            peakColumnPool = Math.max(peakColumnPool, node.columnPoolSize());
            summed = summed.plus(node.pricingAggregate());
        }
        if (iterations != result.getCgIterations()) {
            return String.format(Locale.ROOT, "CG iterations=%d/%d",
                    iterations, result.getCgIterations());
        }
        if (peakColumnPool != result.getPeakColumnPool()) {
            return String.format(Locale.ROOT, "peak column pool=%d/%d",
                    peakColumnPool, result.getPeakColumnPool());
        }
        if (!samePricingAggregate(summed, result.getPricingAggregate())) {
            return "node aggregate sum differs from tree aggregate";
        }
        if (!result.getNodeRuns().isEmpty()) {
            double last = result.getNodeRuns()
                    .get(result.getNodeRuns().size() - 1).objectiveValue();
            double reported = result.getCurrentRmpObjective();
            if (!(Double.isNaN(last) && Double.isNaN(reported))
                    && Double.compare(last, reported) != 0) {
                return "last node RMP objective differs from tree result";
            }
        }
        if (result.getPricingAggregate().getPricingCalls() <= 0
                || result.getPricingAggregate().getPricingCalls()
                    > result.getCgIterations()) {
            return "invalid tree pricing-call count";
        }
        return null;
    }

    private static boolean samePricingAggregate(
            pdp.colgen.ColumnGenerationSolver.PricingAggregate a,
            pdp.colgen.ColumnGenerationSolver.PricingAggregate b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        long[] left = {
                a.getPricingCalls(), a.getPhaseOneCalls(), a.getPhaseTwoCalls(),
                a.getExhaustiveCalls(), a.getLimitedCalls(),
                a.getHeuristicPricingCalls(), a.getHeuristicExhaustiveCalls(),
                a.getHeuristicLimitedCalls(),
                a.getForwardLabelsCreated(), a.getBackwardLabelsCreated(),
                a.getForwardLabelsProcessed(), a.getBackwardLabelsProcessed(),
                a.getForwardLabelsDominated(), a.getBackwardLabelsDominated(),
                a.getForwardLabelsAccepted(), a.getBackwardLabelsAccepted(),
                a.getForwardLabelsRejected(), a.getBackwardLabelsRejected(),
                a.getForwardLabelsRetired(), a.getBackwardLabelsRetired(),
                a.getForwardInactiveLabelsSkipped(),
                a.getBackwardInactiveLabelsSkipped(),
                a.getMergePairsChecked(), a.getForwardTimeMs(),
                a.getBackwardTimeMs(), a.getMergeTimeMs(),
                a.getNegativeRoutesFound(), a.getRoutesReturned(),
                a.getGeneratedColumns(), a.getDuplicateColumns(),
                a.getHeuristicForwardLabelsCreated(),
                a.getHeuristicBackwardLabelsCreated(),
                a.getHeuristicForwardLabelsProcessed(),
                a.getHeuristicBackwardLabelsProcessed(),
                a.getHeuristicForwardLabelsDominated(),
                a.getHeuristicBackwardLabelsDominated(),
                a.getHeuristicMergePairsChecked(),
                a.getHeuristicForwardTimeMs(), a.getHeuristicBackwardTimeMs(),
                a.getHeuristicMergeTimeMs(), a.getHeuristicNegativeRoutesFound(),
                a.getHeuristicRoutesReturned(), a.getHeuristicGeneratedColumns(),
                a.getHeuristicDuplicateColumns(),
                a.getHeuristicForwardCandidateArcs(),
                a.getHeuristicForwardRetainedArcs(),
                a.getHeuristicBackwardCandidateArcs(),
                a.getHeuristicBackwardRetainedArcs(),
                a.getHeuristicForwardMaskRejected(),
                a.getHeuristicBackwardMaskRejected(),
                a.getSrRowsAdded(), a.getRciRowsAdded(), a.getTwoPathRowsAdded(),
                a.getActiveSrRows(), a.getActiveRobustRows()
        };
        long[] right = {
                b.getPricingCalls(), b.getPhaseOneCalls(), b.getPhaseTwoCalls(),
                b.getExhaustiveCalls(), b.getLimitedCalls(),
                b.getHeuristicPricingCalls(), b.getHeuristicExhaustiveCalls(),
                b.getHeuristicLimitedCalls(),
                b.getForwardLabelsCreated(), b.getBackwardLabelsCreated(),
                b.getForwardLabelsProcessed(), b.getBackwardLabelsProcessed(),
                b.getForwardLabelsDominated(), b.getBackwardLabelsDominated(),
                b.getForwardLabelsAccepted(), b.getBackwardLabelsAccepted(),
                b.getForwardLabelsRejected(), b.getBackwardLabelsRejected(),
                b.getForwardLabelsRetired(), b.getBackwardLabelsRetired(),
                b.getForwardInactiveLabelsSkipped(),
                b.getBackwardInactiveLabelsSkipped(),
                b.getMergePairsChecked(), b.getForwardTimeMs(),
                b.getBackwardTimeMs(), b.getMergeTimeMs(),
                b.getNegativeRoutesFound(), b.getRoutesReturned(),
                b.getGeneratedColumns(), b.getDuplicateColumns(),
                b.getHeuristicForwardLabelsCreated(),
                b.getHeuristicBackwardLabelsCreated(),
                b.getHeuristicForwardLabelsProcessed(),
                b.getHeuristicBackwardLabelsProcessed(),
                b.getHeuristicForwardLabelsDominated(),
                b.getHeuristicBackwardLabelsDominated(),
                b.getHeuristicMergePairsChecked(),
                b.getHeuristicForwardTimeMs(), b.getHeuristicBackwardTimeMs(),
                b.getHeuristicMergeTimeMs(), b.getHeuristicNegativeRoutesFound(),
                b.getHeuristicRoutesReturned(), b.getHeuristicGeneratedColumns(),
                b.getHeuristicDuplicateColumns(),
                b.getHeuristicForwardCandidateArcs(),
                b.getHeuristicForwardRetainedArcs(),
                b.getHeuristicBackwardCandidateArcs(),
                b.getHeuristicBackwardRetainedArcs(),
                b.getHeuristicForwardMaskRejected(),
                b.getHeuristicBackwardMaskRejected(),
                b.getSrRowsAdded(), b.getRciRowsAdded(), b.getTwoPathRowsAdded(),
                b.getActiveSrRows(), b.getActiveRobustRows()
        };
        return Arrays.equals(left, right)
                && a.getPrimaryTerminationCounts().equals(
                    b.getPrimaryTerminationCounts())
                && a.getTriggeredLimitCounts().equals(b.getTriggeredLimitCounts())
                && a.getHeuristicPrimaryTerminationCounts().equals(
                    b.getHeuristicPrimaryTerminationCounts())
                && a.getHeuristicTriggeredLimitCounts().equals(
                    b.getHeuristicTriggeredLimitCounts())
                && Objects.equals(a.getPricingStrategy(), b.getPricingStrategy())
                && Objects.equals(a.getForwardDominanceMode(),
                    b.getForwardDominanceMode())
                && Objects.equals(a.getBackwardDominanceMode(),
                    b.getBackwardDominanceMode())
                && Objects.equals(a.getSrDominanceMode(), b.getSrDominanceMode())
                && Objects.equals(a.getHeuristicForwardDominanceMode(),
                    b.getHeuristicForwardDominanceMode())
                && Objects.equals(a.getHeuristicBackwardDominanceMode(),
                    b.getHeuristicBackwardDominanceMode())
                && Objects.equals(a.getHeuristicSrDominanceMode(),
                    b.getHeuristicSrDominanceMode())
                && a.isNgEffective() == b.isNgEffective()
                && a.isCutsEnabled() == b.isCutsEnabled();
    }

    private static int checkActiveRowMasterCertificate(PDPTWInstance instance) {
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> routes = oracle.enumerateAllRoutes();
        ActiveRowFixture fullRows = buildActiveRowFixture(instance, 800);
        MasterProblem completeMaster = new MasterProblem(instance);
        completeMaster.addRobustRows(fullRows.robustRows);
        completeMaster.addCuts(fullRows.cuts);
        completeMaster.setBranchingRules(fullRows.branchingRules);
        int columnId = 0;
        for (TinyRoute route : routes) {
            completeMaster.addColumn(new Column(
                    columnId++, route.nodes, route.cost, 0.0, instance));
        }
        for (int r = 0; r < instance.getNumRequests(); r++) {
            completeMaster.addColumn(new Column(columnId++, r, 1.0e7, instance));
        }
        double expectedObjective = completeMaster.solve();
        int expectedConstraints = instance.getNumRequests() + 1
                + fullRows.robustRows.size() + fullRows.cuts.size()
                + fullRows.branchingRules.size();
        int failures = 0;
        if (!Double.isFinite(expectedObjective)
                || !completeMaster.isSolutionCurrent()
                || completeMaster.isPhaseOneActive()
                || completeMaster.getPhaseOneObjective() > TINY_TOL
                || artificialMass(completeMaster.getColumns(),
                    completeMaster.getSolution()) > TINY_TOL
                || completeMaster.getPositiveRobustArtificialMass() > TINY_TOL
                || completeMaster.getPositiveBranchArtificialMass() > TINY_TOL
                || completeMaster.getNumConstraints() != expectedConstraints
                || !masterDualLayoutValid(completeMaster, fullRows)) {
            System.out.printf("[FAIL] active-row full master precondition: objective=%.12f "
                            + "phaseI=%b phaseMass=%.9g constraints=%d/%d%n",
                    expectedObjective,
                    completeMaster.isSolutionCurrent() && completeMaster.isPhaseOneActive(),
                    completeMaster.isSolutionCurrent()
                            ? completeMaster.getPhaseOneObjective() : Double.NaN,
                    completeMaster.getNumConstraints(), expectedConstraints);
            completeMaster.dispose();
            return 1;
        }

        for (BidirectionalLabelingSolver.PricingStrategy strategy : TINY_PRICING_STRATEGIES) {
            ActiveRowFixture cgRows = buildActiveRowFixture(instance, 900);
            CutManager manager = new CutManager(instance);
            for (SubsetRowCut cut : cgRows.cuts) manager.addCut(cut);
            manager.addRobustRows(cgRows.robustRows);

            pdp.colgen.ColumnGenerationSolver cg =
                    new pdp.colgen.ColumnGenerationSolver(instance);
            cg.setCutManager(manager);
            cg.setEnableCuts(false);
            cg.setEnableRobustSeparation(false);
            cg.setUseNGRoutes(false);
            cg.setBranchingRules(cgRows.branchingRules);
            cg.setPricingStrategy(strategy);
            pdp.colgen.ColumnGenerationSolver.CGResult result = cg.solve();
            MasterProblem solvedMaster = cg.getMaster();
            String aggregateViolation = pricingAggregateViolation(result);
            boolean ok = result.getStatus()
                        == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                    && result.isLowerBoundProven()
                    && !result.isInfeasibilityProven()
                    && result.hasCurrentRmpSolution()
                    && result.getLastPricingResult() != null
                    && result.getLastPricingResult().isExhaustive()
                    && result.getLastPricingResult().getTermination()
                        == BidirectionalLabelingSolver.PricingTermination.COMPLETE
                    && result.getPositiveArtificialMass() <= TINY_TOL
                    && result.getPositiveRobustArtificialMass() <= TINY_TOL
                    && result.getPositiveBranchArtificialMass() <= TINY_TOL
                    && Math.abs(result.getObjectiveValue() - expectedObjective) <= TINY_TOL
                    && result.getModelVersion() == result.getSolvedVersion()
                    && solvedMaster.getNumConstraints() == expectedConstraints
                    && sameActiveRowOrder(solvedMaster, cgRows)
                    && masterDualLayoutValid(solvedMaster, cgRows)
                    && aggregateViolation == null
                    && result.getPricingAggregate().getPricingStrategy()
                        .equals(strategy.name())
                    && !result.getPricingAggregate().isCutsEnabled()
                    && result.getPricingAggregate().getActiveSrRows()
                        == cgRows.cuts.size()
                    && result.getPricingAggregate().getActiveRobustRows()
                        == cgRows.robustRows.size();
            if (!ok) {
                System.out.printf("[FAIL] active-row master certificate %s: expected=%.12f "
                                + "actual=%.12f status=%s proven=%b current=%b "
                                + "art=%.9g robust=%.9g branch=%.9g rows=%d/%d%n",
                        strategy, expectedObjective, result.getObjectiveValue(),
                        result.getStatus(), result.isLowerBoundProven(),
                        result.hasCurrentRmpSolution(), result.getPositiveArtificialMass(),
                        result.getPositiveRobustArtificialMass(),
                        result.getPositiveBranchArtificialMass(),
                        solvedMaster.getNumConstraints(), expectedConstraints);
                if (aggregateViolation != null) {
                    System.out.printf("[FAIL] active-row CG aggregate: %s%n",
                            aggregateViolation);
                }
                failures++;
            }
        }
        completeMaster.dispose();
        if (failures == 0) {
            System.out.printf("[OK] active-row master certificate: %d routes, %d strategies, "
                            + "2 SR + 2 robust + 2 branch rows, objective=%.9f%n",
                    routes.size(), TINY_PRICING_STRATEGIES.length, expectedObjective);
        }
        return failures;
    }

    private static int checkLexicographicPhaseOneCertificate() {
        int failures = 0;
        PDPTWInstance zeroFleet = withVehicleCount(buildWideThreeRequestInstance(), 0,
                "tiny-wide-3-zero-fleet");
        pdp.colgen.ColumnGenerationSolver exact = configuredTinyCg(zeroFleet);
        pdp.colgen.ColumnGenerationSolver.CGResult exactResult = exact.solve();
        boolean exactOk = exactResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.RMP_INFEASIBLE
                && exactResult.isInfeasibilityProven()
                && exactResult.getInfeasibilityProof()
                    == pdp.colgen.ColumnGenerationSolver.InfeasibilityProof.EXHAUSTIVE_PHASE_ONE
                && exactResult.hasCurrentRmpSolution()
                && exactResult.getLastPricingResult() != null
                && exactResult.getLastPricingResult().isExhaustive()
                && exactResult.getPositiveArtificialMass() > TINY_TOL
                && exactResult.getPositiveRobustArtificialMass() <= TINY_TOL
                && exactResult.getPositiveBranchArtificialMass() <= TINY_TOL
                && !exactResult.isLowerBoundProven();
        if (!exactOk) {
            System.out.printf("[FAIL] exact base Phase-I classification: status=%s proof=%s "
                            + "current=%b base=%.9g%n",
                    exactResult.getStatus(), exactResult.getInfeasibilityProof(),
                    exactResult.hasCurrentRmpSolution(),
                    exactResult.getPositiveArtificialMass());
            failures++;
        }

        String oldMaxLabels = System.getProperty("pdp.pricing.maxLabels");
        try {
            System.setProperty("pdp.pricing.maxLabels", "1");
            pdp.colgen.ColumnGenerationSolver limited = configuredTinyCg(zeroFleet);
            pdp.colgen.ColumnGenerationSolver.CGResult limitedResult = limited.solve();
            boolean limitedOk = limitedResult.getStatus()
                        == pdp.colgen.ColumnGenerationSolver.CGStatus.PRICING_LIMITED
                    && !limitedResult.isInfeasibilityProven()
                    && limitedResult.hasCurrentRmpSolution()
                    && limitedResult.getLastPricingResult() != null
                    && !limitedResult.getLastPricingResult().isExhaustive()
                    && limitedResult.getPositiveArtificialMass() > TINY_TOL
                    && !limitedResult.isLowerBoundProven();
            if (!limitedOk) {
                System.out.printf("[FAIL] limited base Phase-I classification: status=%s "
                                + "proof=%s exhaustive=%s base=%.9g%n",
                        limitedResult.getStatus(), limitedResult.getInfeasibilityProof(),
                        limitedResult.getLastPricingResult() != null
                                && limitedResult.getLastPricingResult().isExhaustive(),
                        limitedResult.getPositiveArtificialMass());
                failures++;
            }
        } finally {
            if (oldMaxLabels == null) System.clearProperty("pdp.pricing.maxLabels");
            else System.setProperty("pdp.pricing.maxLabels", oldMaxLabels);
        }

        PDPTWInstance instance = buildWideThreeRequestInstance();
        CutManager.RobustRow rescueRow = robustRow(950, "PHASE-I-RESCUE",
                CutManager.RobustRow.Sense.GE, 1.0,
                Collections.singletonMap(CutManager.RobustRow.arcKey(
                        instance.getDeliveryIndex(0), instance.getPickupIndex(1)), 1.0));
        pdp.colgen.ColumnGenerationSolver rescue = configuredTinyCg(instance);
        CutManager rescueManager = new CutManager(instance);
        rescueManager.addRobustRow(rescueRow);
        rescue.setCutManager(rescueManager);
        pdp.colgen.ColumnGenerationSolver.CGResult rescueResult = rescue.solve();
        boolean rescueOk = rescueResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                && rescueResult.isLowerBoundProven()
                && !rescueResult.isInfeasibilityProven()
                && rescueResult.getPositiveArtificialMass() <= TINY_TOL
                && rescueResult.getPositiveRobustArtificialMass() <= TINY_TOL
                && rescueResult.getLastPricingResult() != null
                && rescueResult.getLastPricingResult().isExhaustive();
        if (!rescueOk) {
            System.out.printf("[FAIL] robust Phase-I rescue: status=%s proof=%s "
                            + "base=%.9g robust=%.9g%n",
                    rescueResult.getStatus(), rescueResult.getInfeasibilityProof(),
                    rescueResult.getPositiveArtificialMass(),
                    rescueResult.getPositiveRobustArtificialMass());
            failures++;
        }

        CutManager.RobustRow unvalidatedRescueRow = new CutManager.RobustRow(
                954, "PHASE-II-UNVALIDATED", CutManager.RobustRow.Sense.GE,
                Collections.singletonMap(CutManager.RobustRow.arcKey(
                        instance.getDeliveryIndex(0), instance.getPickupIndex(1)), 1.0),
                1.0);
        pdp.colgen.ColumnGenerationSolver uncertifiedRescue = configuredTinyCg(instance);
        CutManager uncertifiedRescueManager = new CutManager(instance);
        uncertifiedRescueManager.addRobustRow(unvalidatedRescueRow);
        uncertifiedRescue.setCutManager(uncertifiedRescueManager);
        pdp.colgen.ColumnGenerationSolver.CGResult uncertifiedRescueResult =
                uncertifiedRescue.solve();
        boolean uncertifiedRescueOk = uncertifiedRescueResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.PRICING_COMPLETE
                && !uncertifiedRescueResult.isLowerBoundProven()
                && !uncertifiedRescueResult.isInfeasibilityProven()
                && uncertifiedRescueResult.getPositiveArtificialMass() <= TINY_TOL
                && uncertifiedRescueResult.getPositiveRobustArtificialMass() <= TINY_TOL
                && uncertifiedRescueResult.getLastPricingResult() != null
                && uncertifiedRescueResult.getLastPricingResult().isExhaustive()
                && uncertifiedRescueResult.getTerminationDetail()
                    .contains("validity=NOT_CERTIFIED")
                && uncertifiedRescueResult.getTerminationDetail()
                    .contains("PHASE-II-UNVALIDATED");
        if (!uncertifiedRescueOk) {
            System.out.printf("[FAIL] uncertified robust Phase-II gate: status=%s "
                            + "bound=%b proof=%s robust=%.9g reason=%s%n",
                    uncertifiedRescueResult.getStatus(),
                    uncertifiedRescueResult.isLowerBoundProven(),
                    uncertifiedRescueResult.getInfeasibilityProof(),
                    uncertifiedRescueResult.getPositiveRobustArtificialMass(),
                    uncertifiedRescueResult.getTerminationDetail());
            failures++;
        }

        CutManager.RobustRow impossibleRow = robustRow(951, "PHASE-I-IMPOSSIBLE",
                CutManager.RobustRow.Sense.GE, 1.0,
                Collections.singletonMap(CutManager.RobustRow.arcKey(
                        instance.getEndDepotIndex(), instance.getStartDepotIndex()), 1.0));
        pdp.colgen.ColumnGenerationSolver impossible = configuredTinyCg(instance);
        CutManager impossibleManager = new CutManager(instance);
        impossibleManager.addRobustRow(impossibleRow);
        impossible.setCutManager(impossibleManager);
        pdp.colgen.ColumnGenerationSolver.CGResult impossibleResult = impossible.solve();
        boolean impossibleOk = impossibleResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.RMP_INFEASIBLE
                && impossibleResult.isInfeasibilityProven()
                && impossibleResult.getPositiveRobustArtificialMass() > TINY_TOL
                && impossibleResult.getLastPricingResult() != null
                && impossibleResult.getLastPricingResult().isExhaustive();
        if (!impossibleOk) {
            System.out.printf("[FAIL] robust Phase-I infeasibility: status=%s proof=%s "
                            + "robust=%.9g%n",
                    impossibleResult.getStatus(), impossibleResult.getInfeasibilityProof(),
                    impossibleResult.getPositiveRobustArtificialMass());
            failures++;
        }

        CutManager.RobustRow uncertifiedImpossibleRow = new CutManager.RobustRow(
                955, "PHASE-I-NOT-CERTIFIED", CutManager.RobustRow.Sense.GE,
                Collections.singletonMap(CutManager.RobustRow.arcKey(
                        instance.getEndDepotIndex(), instance.getStartDepotIndex()), 1.0),
                1.0, CutManager.RobustRow.PricingDualCapability.NOT_CERTIFIED,
                CutManager.RobustRow.ValidityCertification
                    .VALID_INEQUALITY_CERTIFIED);
        pdp.colgen.ColumnGenerationSolver uncertifiedImpossible = configuredTinyCg(instance);
        CutManager uncertifiedImpossibleManager = new CutManager(instance);
        uncertifiedImpossibleManager.addRobustRow(uncertifiedImpossibleRow);
        uncertifiedImpossible.setCutManager(uncertifiedImpossibleManager);
        pdp.colgen.ColumnGenerationSolver.CGResult uncertifiedImpossibleResult =
                uncertifiedImpossible.solve();
        boolean uncertifiedImpossibleOk = uncertifiedImpossibleResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.PRICING_LIMITED
                && !uncertifiedImpossibleResult.isInfeasibilityProven()
                && !uncertifiedImpossibleResult.isLowerBoundProven()
                && uncertifiedImpossibleResult.getPositiveRobustArtificialMass() > TINY_TOL
                && uncertifiedImpossibleResult.getLastPricingResult() != null
                && uncertifiedImpossibleResult.getLastPricingResult().isExhaustive()
                && uncertifiedImpossibleResult.getTerminationDetail()
                    .contains("pricingDual=NOT_CERTIFIED")
                && uncertifiedImpossibleResult.getTerminationDetail()
                    .contains("PHASE-I-NOT-CERTIFIED")
                && uncertifiedImpossibleResult.getTerminationDetail().contains("id=955");
        if (!uncertifiedImpossibleOk) {
            System.out.printf("[FAIL] uncertified robust Phase-I gate: status=%s proof=%s "
                            + "bound=%b robust=%.9g reason=%s%n",
                    uncertifiedImpossibleResult.getStatus(),
                    uncertifiedImpossibleResult.getInfeasibilityProof(),
                    uncertifiedImpossibleResult.isLowerBoundProven(),
                    uncertifiedImpossibleResult.getPositiveRobustArtificialMass(),
                    uncertifiedImpossibleResult.getTerminationDetail());
            failures++;
        }

        double tinyCoefficient = 0.5
                * BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE;
        CutManager.RobustRow toleranceRow = robustRow(953, "PHASE-I-TOLERANCE",
                CutManager.RobustRow.Sense.GE, tinyCoefficient,
                Collections.singletonMap(CutManager.RobustRow.arcKey(
                        instance.getDeliveryIndex(0), instance.getPickupIndex(1)),
                        tinyCoefficient));
        pdp.colgen.ColumnGenerationSolver toleranceCg = configuredTinyCg(instance);
        CutManager toleranceManager = new CutManager(instance);
        toleranceManager.addRobustRow(toleranceRow);
        toleranceCg.setCutManager(toleranceManager);
        pdp.colgen.ColumnGenerationSolver.CGResult toleranceResult = toleranceCg.solve();
        boolean toleranceOk = toleranceResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.PRICING_LIMITED
                && !toleranceResult.isInfeasibilityProven()
                && toleranceResult.getPositiveRobustArtificialMass() > TINY_TOL
                && toleranceResult.getLastPricingResult() != null
                && toleranceResult.getLastPricingResult().isExhaustive();
        if (!toleranceOk) {
            System.out.printf("[FAIL] Phase-I pricing-tolerance guard: status=%s proof=%s "
                            + "robust=%.9g%n",
                    toleranceResult.getStatus(), toleranceResult.getInfeasibilityProof(),
                    toleranceResult.getPositiveRobustArtificialMass());
            failures++;
        }

        BranchingRule force = BranchingRule.createArcForce(952,
                instance.getDeliveryIndex(0), instance.getPickupIndex(1), 1, null);
        List<TinyRoute> completeRoutes = new TinyRouteOracle(instance).enumerateAllRoutes();
        boolean rescueArcExists = completeRoutes.stream()
                .anyMatch(route -> containsArc(route.nodes,
                        instance.getDeliveryIndex(0), instance.getPickupIndex(1)));
        MasterProblem forceMaster = new MasterProblem(instance);
        forceMaster.setBranchingRules(List.of(force));
        int forceColumnId = 0;
        for (TinyRoute route : completeRoutes) {
            forceMaster.addColumn(new Column(
                    forceColumnId++, route.nodes, route.cost, 0.0, instance));
        }
        for (int r = 0; r < instance.getNumRequests(); r++) {
            forceMaster.addColumn(new Column(forceColumnId++, r, 1.0e7, instance));
        }
        double forceMasterObjective = forceMaster.solve();
        pdp.colgen.ColumnGenerationSolver branchRescue = configuredTinyCg(instance);
        branchRescue.setBranchingRules(List.of(force));
        pdp.colgen.ColumnGenerationSolver.CGResult branchResult = branchRescue.solve();
        boolean branchOk = rescueArcExists
                && Double.isFinite(forceMasterObjective)
                && !forceMaster.isPhaseOneActive()
                && forceMaster.getPositiveBranchArtificialMass() <= TINY_TOL
                && branchResult.getStatus()
                    == pdp.colgen.ColumnGenerationSolver.CGStatus.LP_OPTIMAL
                && branchResult.isLowerBoundProven()
                && branchResult.getPositiveBranchArtificialMass() <= TINY_TOL
                && Math.abs(branchResult.getObjectiveValue()
                    - forceMasterObjective) <= TINY_TOL
                && branchResult.getLastPricingResult() != null
                && branchResult.getLastPricingResult().isExhaustive();
        if (!branchOk) {
            System.out.printf("[FAIL] branch Phase-I rescue: routeExists=%b full=%.9f "
                            + "cg=%.9f status=%s proof=%s branch=%.9g%n",
                    rescueArcExists, forceMasterObjective, branchResult.getObjectiveValue(),
                    branchResult.getStatus(),
                    branchResult.getInfeasibilityProof(),
                    branchResult.getPositiveBranchArtificialMass());
            failures++;
        }
        forceMaster.dispose();

        if (failures == 0) {
            System.out.println("[OK] lexicographic Phase-I certificate: exact/limited base "
                    + "artificials, robust rescue/infeasibility/tolerance, uncertified-row "
                    + "fail-closed gates and branch-row rescue");
        }
        return failures;
    }

    private static pdp.colgen.ColumnGenerationSolver configuredTinyCg(PDPTWInstance instance) {
        pdp.colgen.ColumnGenerationSolver cg = new pdp.colgen.ColumnGenerationSolver(instance);
        cg.setEnableCuts(false);
        cg.setEnableRobustSeparation(false);
        cg.setUseNGRoutes(false);
        cg.setPricingStrategy(
                BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL);
        return cg;
    }

    private static pdp.colgen.ColumnGenerationSolver configuredCutAwareTreeCg(
            PDPTWInstance instance, ActiveRowFixture rows) {
        pdp.colgen.ColumnGenerationSolver cg = configuredTinyCg(instance);
        cg.setBranchingRules(rows.branchingRules);
        cg.setCutManager(cutManager(instance, rows));
        return cg;
    }

    private static MasterProblem buildCompleteTinyMaster(PDPTWInstance instance,
                                                          List<TinyRoute> routes,
                                                          ActiveRowFixture rows) {
        MasterProblem master = new MasterProblem(instance);
        master.addRobustRows(rows.robustRows);
        master.addCuts(rows.cuts);
        master.setBranchingRules(rows.branchingRules);
        int columnId = 0;
        for (TinyRoute route : routes) {
            master.addColumn(new Column(
                    columnId++, route.nodes, route.cost, 0.0, instance));
        }
        for (int r = 0; r < instance.getNumRequests(); r++) {
            master.addColumn(new Column(columnId++, r, 1.0e7, instance));
        }
        return master;
    }

    private static CutManager cutManager(PDPTWInstance instance, ActiveRowFixture rows) {
        CutManager manager = new CutManager(instance);
        for (SubsetRowCut cut : rows.cuts) manager.addCut(cut);
        manager.addRobustRows(rows.robustRows);
        return manager;
    }

    private static TrackingCutManager trackingCutManager(PDPTWInstance instance,
                                                          ActiveRowFixture rows) {
        TrackingCutManager manager = new TrackingCutManager(instance);
        for (SubsetRowCut cut : rows.cuts) manager.addCut(cut);
        manager.addRobustRows(rows.robustRows);
        return manager;
    }

    private static MasterActivity masterActivity(MasterProblem master,
                                                  ActiveRowFixture rows) {
        return masterActivity(master.getColumns(), master.getSolution(), rows);
    }

    private static MasterActivity masterActivity(List<Column> columns,
                                                  double[] solution,
                                                  ActiveRowFixture rows) {
        if (columns == null || solution == null) {
            return new MasterActivity(Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, false);
        }
        double fleet = 0.0;
        double subsetRow = 0.0;
        double robustRow = 0.0;
        double artificial = 0.0;
        boolean fractional = false;
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            double theta = solution[k];
            if (theta <= TINY_TOL) continue;
            Column column = columns.get(k);
            if (column.isArtificial()) {
                artificial += theta;
                continue;
            }
            fleet += column.getFleetCoefficient() * theta;
            if (!rows.cuts.isEmpty()) {
                subsetRow += rows.cuts.get(0)
                        .getCoefficientForServedRequests(column.getServedRequests()) * theta;
            }
            if (!rows.robustRows.isEmpty()) {
                robustRow += rows.robustRows.get(0)
                        .getRouteCoefficient(column.getNodeSequence()) * theta;
            }
            if (Math.abs(theta - Math.rint(theta)) > TINY_TOL) fractional = true;
        }
        return new MasterActivity(fleet, subsetRow, robustRow, artificial, fractional);
    }

    private static IncumbentAudit auditIncumbent(
            PDPTWInstance instance, BranchAndPrice.BranchAndPriceResult result,
            ActiveRowFixture rows) {
        Set<Integer> served = new HashSet<>();
        double cost = 0.0;
        double fleet = 0.0;
        double subsetActivity = 0.0;
        double robustActivity = 0.0;
        boolean valid = result != null && !result.getColumns().isEmpty();
        if (result == null) return new IncumbentAudit(false, Double.NaN);
        for (Column column : result.getColumns()) {
            if (column == null || column.isArtificial()) {
                valid = false;
                continue;
            }
            List<Integer> sequence = new ArrayList<>();
            for (int node : column.getNodeSequence()) sequence.add(node);
            if (!RouteChecker.isRouteFeasible(instance, sequence)
                    || !Collections.disjoint(served, column.getServedRequests())) {
                valid = false;
            }
            served.addAll(column.getServedRequests());
            cost += column.getCost();
            fleet += column.getFleetCoefficient();
            if (!rows.cuts.isEmpty()) {
                subsetActivity += rows.cuts.get(0)
                        .getCoefficientForServedRequests(column.getServedRequests());
            }
            if (!rows.robustRows.isEmpty()) {
                robustActivity += rows.robustRows.get(0)
                        .getRouteCoefficient(column.getNodeSequence());
            }
        }
        valid = valid
                && served.size() == instance.getNumRequests()
                && fleet <= instance.getNumVehicles() + TINY_TOL
                && (rows.cuts.isEmpty()
                    || subsetActivity <= rows.cuts.get(0).getRhs() + TINY_TOL)
                && (rows.robustRows.isEmpty()
                    || robustActivity + TINY_TOL >= rows.robustRows.get(0).getRhs())
                && Double.isFinite(result.getObjectiveValue())
                && Math.abs(cost - result.getObjectiveValue()) <= TINY_TOL;
        return new IncumbentAudit(valid, cost);
    }

    private static int requestMask(int... requestIds) {
        int mask = 0;
        for (int requestId : requestIds) mask |= 1 << requestId;
        return mask;
    }

    private static long servedMaskCount(List<TinyRoute> routes, int mask) {
        return routes.stream().filter(route -> route.servedMask == mask).count();
    }

    private static PDPTWInstance withVehicleCount(PDPTWInstance source, int vehicles,
                                                   String name) {
        return new PDPTWInstance(name, source.getStartDepot(), source.getEndDepot(),
                source.getRequests(), source.getVehicleCapacity(),
                source.getMaxRouteDuration(), vehicles);
    }

    private static boolean containsArc(int[] route, int from, int to) {
        for (int i = 1; i < route.length; i++) {
            if (route[i - 1] == from && route[i] == to) return true;
        }
        return false;
    }

    private static ActiveRowFixture buildActiveRowFixture(PDPTWInstance instance,
                                                           int idBase) {
        SubsetRowCut srA = new SubsetRowCut(idBase, Set.of(0, 1, 2), 2);
        SubsetRowCut srB = new SubsetRowCut(idBase + 1, Set.of(1, 2, 3), 2);
        Map<Long, Double> departures = new LinkedHashMap<>();
        Map<Long, Double> returns = new LinkedHashMap<>();
        for (int r = 0; r < instance.getNumRequests(); r++) {
            departures.put(CutManager.RobustRow.arcKey(
                    instance.getStartDepotIndex(), instance.getPickupIndex(r)), 1.0);
            returns.put(CutManager.RobustRow.arcKey(
                    instance.getDeliveryIndex(r), instance.getEndDepotIndex()), 1.0);
        }
        CutManager.RobustRow ge = robustRow(idBase + 2, "ACTIVE-GE",
                CutManager.RobustRow.Sense.GE, 1.0, departures);
        CutManager.RobustRow le = robustRow(idBase + 3, "ACTIVE-LE",
                CutManager.RobustRow.Sense.LE, instance.getNumVehicles(), returns);
        BranchingRule vehicleUp = BranchingRule.createVehicleCountUp(
                idBase + 4, 1.4, 1, null);
        BranchingRule requestZeroDown = BranchingRule.createSetOutflowDown(
                idBase + 5,
                bitSet(instance.getPickupIndex(0), instance.getDeliveryIndex(0)),
                1.4, 2, vehicleUp);
        return new ActiveRowFixture(List.of(srA, srB), List.of(ge, le),
                List.of(vehicleUp, requestZeroDown));
    }

    private static ActiveRowFixture buildCutAwareTreeRows(PDPTWInstance instance,
                                                           int idBase) {
        return buildCutAwareTreeRows(instance, idBase, Collections.emptyList());
    }

    private static ActiveRowFixture buildCutAwareTreeRows(
            PDPTWInstance instance, int idBase,
            List<BranchingRule> branchingRules) {
        SubsetRowCut sr = new SubsetRowCut(idBase, Set.of(0, 3, 4), 2);
        Map<Long, Double> departures = new LinkedHashMap<>();
        for (int r = 0; r < instance.getNumRequests(); r++) {
            departures.put(CutManager.RobustRow.arcKey(
                    instance.getStartDepotIndex(), instance.getPickupIndex(r)), 1.0);
        }
        CutManager.RobustRow robust = robustRow(idBase + 1,
                "ACTIVE-TREE-DEPARTURES", CutManager.RobustRow.Sense.GE,
                2.5, departures);
        return new ActiveRowFixture(List.of(sr), List.of(robust), branchingRules);
    }

    private static boolean sameActiveRowOrder(MasterProblem master, ActiveRowFixture rows) {
        return sameActiveRowOrder(master.getActiveRobustRows(), master.getActiveCuts(),
                master.getBranchingRules(), rows);
    }

    private static boolean sameActiveRowOrder(
            pdp.colgen.ColumnGenerationSolver.CGResult result,
            ActiveRowFixture rows) {
        return sameActiveRowOrder(result.getActiveRobustRows(), result.getActiveCuts(),
                result.getActiveBranchingRules(), rows);
    }

    private static boolean sameActiveRowOrder(
            List<CutManager.RobustRow> actualRobustRows,
            List<SubsetRowCut> actualCuts,
            List<BranchingRule> actualBranchingRules,
            ActiveRowFixture rows) {
        if (actualRobustRows.size() != rows.robustRows.size()
                || actualCuts.size() != rows.cuts.size()
                || actualBranchingRules.size() != rows.branchingRules.size()) {
            return false;
        }
        for (int i = 0; i < rows.robustRows.size(); i++) {
            CutManager.RobustRow actual = actualRobustRows.get(i);
            CutManager.RobustRow expected = rows.robustRows.get(i);
            if (!actual.getFamily().equals(expected.getFamily())
                    || actual.getSense() != expected.getSense()
                    || Math.abs(actual.getRhs() - expected.getRhs()) > TINY_TOL
                    || !actual.getArcCoefficients().equals(
                        expected.getArcCoefficients())) return false;
        }
        for (int i = 0; i < rows.cuts.size(); i++) {
            if (!actualCuts.get(i).equals(rows.cuts.get(i))) return false;
        }
        for (int i = 0; i < rows.branchingRules.size(); i++) {
            BranchingRule actual = actualBranchingRules.get(i);
            BranchingRule expected = rows.branchingRules.get(i);
            if (actual.getType() != expected.getType()
                    || actual.isLeftBranch() != expected.isLeftBranch()
                    || Math.abs(actual.getRowRhs() - expected.getRowRhs()) > TINY_TOL
                    || actual.getNodeA() != expected.getNodeA()
                    || actual.getNodeB() != expected.getNodeB()
                    || actual.getRequestA() != expected.getRequestA()
                    || actual.getRequestB() != expected.getRequestB()
                    || !Objects.equals(actual.getVertexSet(), expected.getVertexSet())) {
                return false;
            }
        }
        return true;
    }

    private static boolean masterDualLayoutValid(MasterProblem master,
                                                 ActiveRowFixture rows) {
        double[] flat = master.getDualPrices();
        double[] requests = master.getRequestDuals();
        double[] robust = master.getRobustDuals();
        double[] cuts = master.getCutDuals();
        double[] branches = master.getBranchDuals();
        int expectedLength = requests.length + 1 + robust.length
                + cuts.length + branches.length;
        if (flat.length != expectedLength
                || robust.length != rows.robustRows.size()
                || cuts.length != rows.cuts.size()
                || branches.length != rows.branchingRules.size()) return false;
        for (double dual : flat) if (!Double.isFinite(dual)) return false;
        int offset = 0;
        for (double request : requests) {
            if (Math.abs(flat[offset++] - request) > TINY_TOL) return false;
        }
        if (Math.abs(flat[offset++] - master.getFleetDual()) > TINY_TOL) return false;
        for (int i = 0; i < robust.length; i++) {
            if (Math.abs(flat[offset++] - robust[i]) > TINY_TOL) return false;
            if (rows.robustRows.get(i).getSense() == CutManager.RobustRow.Sense.GE) {
                if (robust[i] < -TINY_TOL) return false;
            } else if (robust[i] > TINY_TOL) return false;
        }
        for (double dual : cuts) {
            if (Math.abs(flat[offset++] - dual) > TINY_TOL || dual > TINY_TOL) return false;
        }
        for (int i = 0; i < branches.length; i++) {
            if (Math.abs(flat[offset++] - branches[i]) > TINY_TOL) return false;
            BranchingRule.BranchType type = rows.branchingRules.get(i).getType();
            if (type != BranchingRule.BranchType.VEHICLE_COUNT
                    && type != BranchingRule.BranchType.SET_OUTFLOW) return false;
            if (rows.branchingRules.get(i).isLeftBranch()) {
                if (branches[i] > TINY_TOL) return false;
            } else if (branches[i] < -TINY_TOL) return false;
        }
        return offset == flat.length;
    }

    private static double artificialMass(List<Column> columns, double[] solution) {
        double mass = 0.0;
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            if (columns.get(k).isArtificial() && solution[k] > TINY_TOL) {
                mass += solution[k];
            }
        }
        return mass;
    }

    private static class ActiveRowFixture {
        final List<SubsetRowCut> cuts;
        final List<CutManager.RobustRow> robustRows;
        final List<BranchingRule> branchingRules;

        ActiveRowFixture(List<SubsetRowCut> cuts,
                         List<CutManager.RobustRow> robustRows,
                         List<BranchingRule> branchingRules) {
            this.cuts = cuts;
            this.robustRows = robustRows;
            this.branchingRules = branchingRules;
        }
    }

    private record MasterActivity(double fleet, double subsetRow,
                                  double robustRow, double artificialMass,
                                  boolean fractional) {}

    private record IncumbentAudit(boolean valid, double cost) {}

    private static final class TrackingCutManager extends CutManager {
        final boolean suppressRobustRows;
        final boolean suppressSrCuts;
        int cutReads;
        int robustReads;
        int srSeparationCalls;
        int roundedCapacitySeparationCalls;
        int twoPathSeparationCalls;
        final List<Set<Integer>> separatedSubsets = new ArrayList<>();
        final List<Double> separatedViolations = new ArrayList<>();
        final List<String> separationOrder = new ArrayList<>();

        TrackingCutManager(PDPTWInstance instance) {
            this(instance, false, false);
        }

        TrackingCutManager(PDPTWInstance instance, boolean suppressRobustRows) {
            this(instance, suppressRobustRows, false);
        }

        TrackingCutManager(PDPTWInstance instance, boolean suppressRobustRows,
                           boolean suppressSrCuts) {
            super(instance);
            this.suppressRobustRows = suppressRobustRows;
            this.suppressSrCuts = suppressSrCuts;
        }

        @Override
        public List<SubsetRowCut> getCuts() {
            cutReads++;
            return super.getCuts();
        }

        @Override
        public List<CutManager.RobustRow> getRobustRows() {
            robustReads++;
            return super.getRobustRows();
        }

        @Override
        public List<SubsetRowCut> separateCuts(List<Column> columns, double[] solution) {
            srSeparationCalls++;
            separationOrder.add("SR");
            if (suppressSrCuts) return Collections.emptyList();
            List<SubsetRowCut> separated = super.separateCuts(columns, solution);
            for (SubsetRowCut cut : separated) {
                separatedSubsets.add(Set.copyOf(cut.getSubsetRequests()));
                separatedViolations.add(
                        subsetRowActivity(columns, solution, cut) - cut.getRhs());
            }
            return separated;
        }

        @Override
        public List<CutManager.RobustRow> separateRoundedCapacityCuts(
                List<Column> columns, double[] solution) {
            roundedCapacitySeparationCalls++;
            separationOrder.add("RCI");
            if (suppressRobustRows) return Collections.emptyList();
            return super.separateRoundedCapacityCuts(columns, solution);
        }

        @Override
        public List<CutManager.RobustRow> separateTwoPathCuts(
                List<Column> columns, double[] solution) {
            twoPathSeparationCalls++;
            separationOrder.add("2PATH");
            if (suppressRobustRows) return Collections.emptyList();
            return super.separateTwoPathCuts(columns, solution);
        }
    }

    private static int checkReducedCostToleranceCase(PDPTWInstance instance) {
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        TinyRoute cheapestSingle = null;
        for (TinyRoute route : oracle.enumerateAllRoutes()) {
            if (route.servedMask == 1
                    && (cheapestSingle == null || route.cost < cheapestSingle.cost)) {
                cheapestSingle = route;
            }
        }
        if (cheapestSingle == null) {
            System.out.println("[FAIL] pricing tolerance case has no single-request route");
            return 1;
        }

        double[] duals = new double[instance.getNumRequests()];
        duals[0] = cheapestSingle.cost
                + 0.5 * BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE;
        BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, null);
        pricing.setCuts(Collections.emptyList());
        pricing.setBranchingRules(Collections.emptyList());
        pricing.setDualPrices(duals, 0.0);

        double directReducedCost = cheapestSingle.reducedCost(duals, 0.0);
        int failures = 0;
        for (BidirectionalLabelingSolver.PricingStrategy strategy : TINY_PRICING_STRATEGIES) {
            pricing.setPricingStrategy(strategy);
            BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
            boolean ok = directReducedCost < 0.0
                    && directReducedCost
                    >= -BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE
                    && result.isExhaustive()
                    && result.getRoutes().isEmpty();
            if (!ok) {
                System.out.printf("[FAIL] pricing tolerance case %s: directRC=%.12g "
                                + "termination=%s routes=%d%n",
                        strategy, directReducedCost, result.getTermination(),
                        result.getRoutes().size());
                failures++;
            }
        }
        if (failures == 0) {
            System.out.printf("[OK] pricing tolerance case: directRC=%.9g, "
                            + "route intentionally omitted by %d strategies%n",
                    directReducedCost, TINY_PRICING_STRATEGIES.length);
        }
        return failures;
    }

    /**
     * Compare all seven pricing strategies against an independent route
     * enumeration with nonzero SR, robust-row and SET_OUTFLOW branch duals.
     * The four cases vary magnitudes of this combined row family; the
     * individual SR, robust and branch contracts are checked separately above.
     * This is deliberately a fixed-dual arithmetic contract; it does not
     * claim that the heuristic robust separation itself is exhaustive.
     */
    private static int checkCutAwarePricingCertificate(PDPTWInstance instance) {
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> allRoutes = oracle.enumerateAllRoutes();
        SubsetRowCut sr = new SubsetRowCut(601, Set.of(0, 1, 2), 2);
        Map<Long, Double> geCoefficients = new LinkedHashMap<>();
        geCoefficients.put(CutManager.RobustRow.arcKey(
                instance.getStartDepotIndex(), instance.getPickupIndex(0)), 0.75);
        geCoefficients.put(CutManager.RobustRow.arcKey(
                instance.getPickupIndex(0), instance.getDeliveryIndex(0)), 0.25);
        CutManager.RobustRow ge = new CutManager.RobustRow(
                602, "RCI", CutManager.RobustRow.Sense.GE, geCoefficients, 1.0);
        Map<Long, Double> leCoefficients = new LinkedHashMap<>();
        leCoefficients.put(CutManager.RobustRow.arcKey(
                instance.getPickupIndex(1), instance.getDeliveryIndex(1)), -0.5);
        leCoefficients.put(CutManager.RobustRow.arcKey(
                instance.getPickupIndex(2), instance.getDeliveryIndex(2)), 0.25);
        CutManager.RobustRow le = new CutManager.RobustRow(
                603, "2PATH", CutManager.RobustRow.Sense.LE, leCoefficients, 2.0);
        BitSet branchSet = bitSet(instance.getPickupIndex(0), instance.getDeliveryIndex(0));
        pdp.branching.BranchingRule branch =
                pdp.branching.BranchingRule.createSetOutflowUp(
                        604, branchSet, 0.4, 1, null);
        List<SubsetRowCut> cuts = List.of(sr);
        List<CutManager.RobustRow> robustRows = List.of(ge, le);
        List<pdp.branching.BranchingRule> branchingRules = List.of(branch);
        int failures = 0;
        Map<String, String> oldProperties = setUnlimitedTinyPricingProperties();
        try {
            for (int caseId = 0; caseId < 4; caseId++) {
                sr.setSigma(-(0.75 + 0.5 * caseId));
                ge.setOmega(0.5 + 0.25 * caseId);
                le.setOmega(-0.35 - 0.15 * caseId);
                double[] requestDuals = fixedRequestDuals(instance.getNumRequests(), caseId + 1);
                double fleetDual = -1.0 - 0.5 * caseId;
                double[] branchDuals = {0.8 + 0.2 * caseId};
                double expectedMin = 0.0;
                for (TinyRoute route : allRoutes) {
                    expectedMin = Math.min(expectedMin, route.reducedCost(
                            requestDuals, fleetDual, cuts, robustRows,
                            branchingRules, branchDuals, instance));
                }

                for (BidirectionalLabelingSolver.PricingStrategy strategy
                        : TINY_PRICING_STRATEGIES) {
                    BidirectionalLabelingSolver pricing =
                            new BidirectionalLabelingSolver(instance, null);
                    pricing.setPricingStrategy(strategy);
                    pricing.setDualPrices(requestDuals, fleetDual);
                    pricing.setCuts(cuts);
                    pricing.setRobustRows(robustRows);
                    pricing.setBranchingRules(branchingRules);
                    pricing.setBranchingDuals(branchDuals);
                    int auditBefore = BidirectionalLabelingSolver.auditMismatchCount;
                    BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
                    String context = String.format(Locale.ROOT,
                            "cut-aware case=%d strategy=%s", caseId, strategy);
                    if (!result.isExhaustive()
                            || result.getTermination()
                                != BidirectionalLabelingSolver.PricingTermination.COMPLETE) {
                        System.out.printf("[FAIL] %s incomplete pricing: %s%n",
                                context, result.getTermination());
                        failures++;
                    }
                    if (BidirectionalLabelingSolver.auditMismatchCount != auditBefore) {
                        System.out.printf("[FAIL] %s internal RC audit mismatch%n", context);
                        failures++;
                    }
                    double actualMin = 0.0;
                    Set<String> seen = new HashSet<>();
                    for (BidirectionalLabelingSolver.PricingRoute route : result.getRoutes()) {
                        TinyRoute direct = oracle.evaluateRoute(route.nodes);
                        double directRc = direct == null ? Double.NaN : direct.reducedCost(
                                requestDuals, fleetDual, cuts, robustRows,
                                branchingRules, branchDuals, instance);
                        actualMin = Math.min(actualMin, route.reducedCost);
                        if (direct == null
                                || Math.abs(route.cost - direct.cost) > TINY_TOL
                                || Math.abs(route.reducedCost - directRc) > TINY_TOL) {
                            System.out.printf("[FAIL] %s returned-route direct audit route=%s%n",
                                    context, Arrays.toString(route.nodes));
                            failures++;
                        }
                        if (!seen.add(Arrays.toString(route.nodes))) {
                            System.out.printf("[FAIL] %s duplicate returned route=%s%n",
                                    context, Arrays.toString(route.nodes));
                            failures++;
                        }
                    }
                    if (Math.abs(expectedMin - actualMin) > TINY_TOL) {
                        System.out.printf("[FAIL] %s min RC expected=%.12f actual=%.12f%n",
                                context, expectedMin, actualMin);
                        failures++;
                    }
                }
            }
        } finally {
            restoreProperties(oldProperties);
        }
        if (failures == 0) {
            System.out.println("[OK] cut-aware pricing contract: 4 fixed dual cases x 7 strategies, "
                    + "SR + robust GE/LE + SET_OUTFLOW branch duals");
        }
        return failures;
    }

    /**
     * Stronger mixed-row certificate with overlapping SR resources, multiple
     * robust rows and a realistic chain of aggregate branching rows. The full
     * baseline must reproduce the enumerated negative route set. Dominance and
     * half-way strategies may omit dominated negative routes, but must return
     * only oracle routes and preserve the exact minimum reduced cost.
     */
    private static int checkMultiRowCutAwarePricingCertificate(PDPTWInstance instance) {
        TinyRouteOracle oracle = new TinyRouteOracle(instance);
        List<TinyRoute> allRoutes = oracle.enumerateAllRoutes();
        SubsetRowCut srA = new SubsetRowCut(701, Set.of(0, 1, 2), 2);
        SubsetRowCut srB = new SubsetRowCut(702, Set.of(1, 2, 3), 2);
        List<SubsetRowCut> cuts = List.of(srA, srB);

        CutManager.RobustRow geA = robustRow(703, "RCI-A", CutManager.RobustRow.Sense.GE,
                1.0, arcMap(
                        instance.getStartDepotIndex(), instance.getPickupIndex(0), 0.35,
                        instance.getPickupIndex(1), instance.getDeliveryIndex(1), 0.25));
        CutManager.RobustRow geB = robustRow(704, "RCI-B", CutManager.RobustRow.Sense.GE,
                1.0, arcMap(
                        instance.getStartDepotIndex(), instance.getPickupIndex(3), 0.40,
                        instance.getDeliveryIndex(2), instance.getEndDepotIndex(), 0.20));
        CutManager.RobustRow leA = robustRow(705, "2PATH-A", CutManager.RobustRow.Sense.LE,
                2.0, arcMap(
                        instance.getPickupIndex(2), instance.getDeliveryIndex(2), -0.40,
                        instance.getPickupIndex(0), instance.getDeliveryIndex(0), 0.15));
        CutManager.RobustRow leB = robustRow(706, "2PATH-B", CutManager.RobustRow.Sense.LE,
                2.0, arcMap(
                        instance.getDeliveryIndex(1), instance.getPickupIndex(3), 0.30,
                        instance.getPickupIndex(3), instance.getDeliveryIndex(3), -0.25));
        List<CutManager.RobustRow> robustRows = List.of(geA, geB, leA, leB);

        BranchingRule vehicleUp = BranchingRule.createVehicleCountUp(707, 0.4, 1, null);
        BitSet firstPair = bitSet(instance.getPickupIndex(0), instance.getDeliveryIndex(0),
                instance.getPickupIndex(1), instance.getDeliveryIndex(1));
        BranchingRule pairDown = BranchingRule.createSetOutflowDown(
                708, firstPair, 1.6, 2, vehicleUp);
        BitSet requestTwo = bitSet(instance.getPickupIndex(2), instance.getDeliveryIndex(2));
        BranchingRule requestTwoUp = BranchingRule.createSetOutflowUp(
                709, requestTwo, 0.4, 3, pairDown);
        List<BranchingRule> branchingRules = List.of(vehicleUp, pairDown, requestTwoUp);

        int failures = 0;
        long tailoredRemovedRoutes = 0L;
        long conservativeDominatedTotal = 0L;
        long tailoredDominatedTotal = 0L;
        int tailoredDominanceGainComparisons = 0;
        for (int caseId = 0; caseId < 3; caseId++) {
            srA.setSigma(-(0.55 + 0.35 * caseId));
            srB.setSigma(-(0.80 + 0.25 * caseId));
            geA.setOmega(0.35 + 0.20 * caseId);
            geB.setOmega(0.60 + 0.15 * caseId);
            leA.setOmega(-0.30 - 0.10 * caseId);
            leB.setOmega(-0.45 - 0.20 * caseId);
            double[] requestDuals = fixedRequestDuals(instance.getNumRequests(), 3 + 3 * caseId);
            double fleetDual = -0.75 - 0.5 * caseId;
            double[] branchDuals = {
                    0.40 + 0.15 * caseId,
                    -0.35 - 0.10 * caseId,
                    0.55 + 0.20 * caseId
            };

            Map<String, Double> expectedNegative = new LinkedHashMap<>();
            double expectedMin = 0.0;
            for (TinyRoute route : allRoutes) {
                double rc = route.reducedCost(requestDuals, fleetDual, cuts, robustRows,
                        branchingRules, branchDuals, instance);
                expectedMin = Math.min(expectedMin, rc);
                if (rc < -BidirectionalLabelingSolver.REDUCED_COST_TOLERANCE) {
                    expectedNegative.put(Arrays.toString(route.nodes), rc);
                }
            }

            for (BidirectionalLabelingSolver.PricingStrategy strategy
                    : TINY_PRICING_STRATEGIES) {
                Map<Label.SrDominanceMode, Set<String>> routeSets =
                        new EnumMap<>(Label.SrDominanceMode.class);
                Map<Label.SrDominanceMode, Double> minimumReducedCosts =
                        new EnumMap<>(Label.SrDominanceMode.class);
                Map<Label.SrDominanceMode, Long> dominatedLabels =
                        new EnumMap<>(Label.SrDominanceMode.class);

                for (Label.SrDominanceMode srMode : Label.SrDominanceMode.values()) {
                    BidirectionalLabelingSolver pricing =
                            new BidirectionalLabelingSolver(instance, null);
                    pricing.setPricingStrategy(strategy);
                    pricing.setSrDominanceMode(srMode);
                    pricing.setDualPrices(requestDuals, fleetDual);
                    pricing.setCuts(cuts);
                    pricing.setRobustRows(robustRows);
                    pricing.setBranchingRules(branchingRules);
                    pricing.setBranchingDuals(branchDuals);
                    int auditBefore = BidirectionalLabelingSolver.auditMismatchCount;
                    BidirectionalLabelingSolver.PricingResult result = pricing.solvePricing();
                    String context = String.format(Locale.ROOT,
                            "multi-row case=%d strategy=%s sr=%s",
                            caseId, strategy, srMode);

                    if (!result.isExhaustive()
                            || result.getTermination()
                                != BidirectionalLabelingSolver.PricingTermination.COMPLETE) {
                        System.out.printf("[FAIL] %s incomplete pricing: %s limits=%s%n",
                                context, result.getTermination(), result.getTriggeredLimits());
                        failures++;
                    }
                    if (result.getStats().getSrDominanceMode() != srMode) {
                        System.out.printf("[FAIL] %s stats SR mode=%s%n",
                                context, result.getStats().getSrDominanceMode());
                        failures++;
                    }
                    if (BidirectionalLabelingSolver.auditMismatchCount != auditBefore) {
                        System.out.printf("[FAIL] %s internal RC audit mismatch%n", context);
                        failures++;
                    }

                    Map<String, Double> actualNegative = new LinkedHashMap<>();
                    double actualMin = 0.0;
                    for (BidirectionalLabelingSolver.PricingRoute route : result.getRoutes()) {
                        String key = Arrays.toString(route.nodes);
                        TinyRoute direct = oracle.evaluateRoute(route.nodes);
                        double directRc = direct == null ? Double.NaN : direct.reducedCost(
                                requestDuals, fleetDual, cuts, robustRows,
                                branchingRules, branchDuals, instance);
                        actualMin = Math.min(actualMin, route.reducedCost);
                        if (direct == null
                                || Math.abs(route.cost - direct.cost) > TINY_TOL
                                || Math.abs(route.reducedCost - directRc) > TINY_TOL) {
                            System.out.printf("[FAIL] %s returned-route direct audit route=%s%n",
                                    context, key);
                            failures++;
                        }
                        if (actualNegative.put(key, route.reducedCost) != null) {
                            System.out.printf("[FAIL] %s duplicate returned route=%s%n",
                                    context, key);
                            failures++;
                        }
                    }
                    if (Math.abs(expectedMin - actualMin) > TINY_TOL) {
                        System.out.printf("[FAIL] %s min RC expected=%.12f actual=%.12f%n",
                                context, expectedMin, actualMin);
                        failures++;
                    }
                    Set<String> extra = new LinkedHashSet<>(actualNegative.keySet());
                    extra.removeAll(expectedNegative.keySet());
                    if (!extra.isEmpty()) {
                        System.out.printf("[FAIL] %s returned %d routes outside exhaustive oracle%n",
                                context, extra.size());
                        failures++;
                    }
                    if (strategy == BidirectionalLabelingSolver.PricingStrategy.BIDIRECTIONAL_FULL
                            && !expectedNegative.keySet().equals(actualNegative.keySet())) {
                        Set<String> missing = new LinkedHashSet<>(expectedNegative.keySet());
                        missing.removeAll(actualNegative.keySet());
                        System.out.printf("[FAIL] %s full-baseline route-set mismatch expected=%d "
                                        + "actual=%d missing=%d%n",
                                context, expectedNegative.size(), actualNegative.size(), missing.size());
                        failures++;
                    }
                    routeSets.put(srMode, new LinkedHashSet<>(actualNegative.keySet()));
                    minimumReducedCosts.put(srMode, actualMin);
                    dominatedLabels.put(srMode,
                            result.getStats().getForwardLabelsDominated()
                                    + result.getStats().getBackwardLabelsDominated());
                }

                Set<String> conservativeRoutes =
                        routeSets.get(Label.SrDominanceMode.CONSERVATIVE);
                Set<String> tailoredRoutes = routeSets.get(Label.SrDominanceMode.TAILORED);
                Set<String> tailoredExtra = new LinkedHashSet<>(tailoredRoutes);
                tailoredExtra.removeAll(conservativeRoutes);
                if (!tailoredExtra.isEmpty()) {
                    System.out.printf("[FAIL] multi-row case=%d strategy=%s tailored returned "
                                    + "%d routes absent from conservative mode%n",
                            caseId, strategy, tailoredExtra.size());
                    failures++;
                }
                Set<String> removed = new LinkedHashSet<>(conservativeRoutes);
                removed.removeAll(tailoredRoutes);
                tailoredRemovedRoutes += removed.size();
                if (Math.abs(minimumReducedCosts.get(Label.SrDominanceMode.CONSERVATIVE)
                        - minimumReducedCosts.get(Label.SrDominanceMode.TAILORED)) > TINY_TOL) {
                    System.out.printf("[FAIL] multi-row case=%d strategy=%s SR mode min-RC "
                                    + "mismatch conservative=%.12f tailored=%.12f%n",
                            caseId, strategy,
                            minimumReducedCosts.get(Label.SrDominanceMode.CONSERVATIVE),
                            minimumReducedCosts.get(Label.SrDominanceMode.TAILORED));
                    failures++;
                }
                long conservativeDominated =
                        dominatedLabels.get(Label.SrDominanceMode.CONSERVATIVE);
                long tailoredDominated = dominatedLabels.get(Label.SrDominanceMode.TAILORED);
                conservativeDominatedTotal += conservativeDominated;
                tailoredDominatedTotal += tailoredDominated;
                if (tailoredDominated > conservativeDominated) {
                    tailoredDominanceGainComparisons++;
                }
            }
        }
        if (tailoredRemovedRoutes == 0 || tailoredDominanceGainComparisons == 0) {
            System.out.printf("[FAIL] multi-row tailored SR mode was not exercised: "
                            + "removedRoutes=%d dominanceGainComparisons=%d%n",
                    tailoredRemovedRoutes, tailoredDominanceGainComparisons);
            failures++;
        }
        if (failures == 0) {
            System.out.println("[OK] multi-row cut-aware pricing contract: 3 dual cases x 7 "
                    + "strategies x 2 SR dominance modes, tailored subset + exact min RC "
                    + "under 2 overlapping SR, 4 robust GE/LE and vehicle/2 SET_OUTFLOW "
                    + String.format(Locale.ROOT,
                        "rows; removedRoutes=%d dominated=%d/%d gainComparisons=%d",
                        tailoredRemovedRoutes, conservativeDominatedTotal,
                        tailoredDominatedTotal, tailoredDominanceGainComparisons));
        }
        return failures;
    }

    private static CutManager.RobustRow robustRow(int id, String family,
                                                   CutManager.RobustRow.Sense sense,
                                                   double rhs, Map<Long, Double> coefficients) {
        return CutManager.RobustRow.certifiedArcAdditive(
                id, family, sense, coefficients, rhs);
    }

    private static Map<Long, Double> arcMap(int fromA, int toA, double valueA,
                                             int fromB, int toB, double valueB) {
        Map<Long, Double> coefficients = new LinkedHashMap<>();
        coefficients.put(CutManager.RobustRow.arcKey(fromA, toA), valueA);
        coefficients.put(CutManager.RobustRow.arcKey(fromB, toB), valueB);
        return coefficients;
    }

    private static Map<String, String> setUnlimitedTinyPricingProperties() {
        Map<String, String> old = new LinkedHashMap<>();
        setProperty(old, "pdp.pricing.timeLimitMs", "-1");
        setProperty(old, "pdp.pricing.maxLabels", "0");
        setProperty(old, "pdp.pricing.mergeTimeLimitMs", "-1");
        setProperty(old, "pdp.pricing.maxMergePairs", "0");
        setProperty(old, "pdp.pricing.maxRoutesPerIter", "0");
        setProperty(old, "pdp.cg.maxIterations", "500");
        return old;
    }

    private static void setProperty(Map<String, String> old, String key, String value) {
        old.put(key, System.getProperty(key));
        System.setProperty(key, value);
    }

    private static void restoreProperties(Map<String, String> old) {
        for (Map.Entry<String, String> entry : old.entrySet()) {
            if (entry.getValue() == null) System.clearProperty(entry.getKey());
            else System.setProperty(entry.getKey(), entry.getValue());
        }
    }

    private static PDPTWInstance buildWideThreeRequestInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 120, 0, 0);
        Node end = new Node(7, -1, Node.NodeType.DEPOT,
                0, 0, 0, 120, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 1, 0, 4, 0, 0, 100, 0, 100, 2),
                tinyRequest(1, 3, 4, 0, 1, 0, 4, 0, 100, 0, 100, 2),
                tinyRequest(2, 5, 6, 1, 1, 4, 4, 0, 100, 0, 100, 2));
        return new PDPTWInstance("tiny-wide-3", start, end, requests,
                6.0, 120.0, 3);
    }

    private static PDPTWInstance buildSrScaleInstance(int numRequests) {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 10000, 0, 0);
        Node end = new Node(2 * numRequests + 1, -1, Node.NodeType.DEPOT,
                0, 0, 0, 10000, 0, 0);
        List<Request> requests = new ArrayList<>();
        for (int r = 0; r < numRequests; r++) {
            requests.add(tinyRequest(r, 2 * r + 1, 2 * r + 2,
                    r + 1, 0, r + 1, 1,
                    0, 10000, 0, 10000, 1));
        }
        return new PDPTWInstance("tiny-sr-scale-" + numRequests, start, end,
                requests, numRequests, 10000.0, numRequests);
    }

    /**
     * Three symmetric requests with capacity two. Pair routes are feasible,
     * triple routes are capacity-infeasible, and the two-vehicle fleet makes
     * the fractional pair-route cover visible to the root RMP.
     */
    private static PDPTWInstance buildFractionalThreeRequestInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 1000, 0, 0);
        Node end = new Node(7, -1, Node.NodeType.DEPOT,
                0, 0, 0, 1000, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 10, 0, 10, 0,
                        0, 100, 100, 1000, 1),
                tinyRequest(1, 3, 4, 10, 1, 10, 1,
                        0, 100, 100, 1000, 1),
                tinyRequest(2, 5, 6, 10, -1, 10, -1,
                        0, 100, 100, 1000, 1));
        return new PDPTWInstance("tiny-fractional-pair-3", start, end,
                requests, 2.0, 1000.0, 2);
    }

    /**
     * Two time-window-separated clusters. The three-request cluster has only
     * single and pair routes, while the two-request cluster has its pair route.
     * The complete root LP therefore uses 2.5 routes; an integer solution uses
     * exactly three routes.
     */
    private static PDPTWInstance buildCutAwareFractionalFiveRequestInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 1000, 0, 0);
        Node end = new Node(11, -1, Node.NodeType.DEPOT,
                0, 0, 0, 1000, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 10, 0, 10, 0,
                        0, 11, 20, 1000, 1),
                tinyRequest(1, 3, 4, 10, 0, 10, 0,
                        0, 11, 20, 1000, 1),
                tinyRequest(2, 5, 6, 10, 0, 10, 0,
                        0, 11, 20, 1000, 1),
                tinyRequest(3, 7, 8, -10, 0, -10, 0,
                        0, 11, 20, 1000, 1),
                tinyRequest(4, 9, 10, -10, 0, -10, 0,
                        0, 11, 20, 1000, 1));
        return new PDPTWInstance("tiny-cut-aware-fractional-5", start, end,
                requests, 2.0, 1000.0, 3);
    }

    /**
     * A route-incompatible K3 and chordless C5. Only the K3 triple violates an
     * SR(l=2) row; the C5 survives that cut as a 2.5-route fractional cover.
     * Delivery ready times and capacity exclude cross-cluster and longer routes.
     */
    private static PDPTWInstance buildSeparatedCutFractionalEightRequestInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 200, 0, 0);
        Node end = new Node(17, -1, Node.NodeType.DEPOT,
                0, 0, 0, 200, 0, 0);
        double triangleX = 32.360679774998;
        double triangleY = 23.511410091699;
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, triangleX, triangleY, 0, 0,
                        0, 41.5, 50, 200, 1),
                tinyRequest(1, 3, 4, triangleX, triangleY, 0, 0,
                        0, 41.5, 50, 200, 1),
                tinyRequest(2, 5, 6, triangleX, triangleY, 0, 0,
                        0, 41.5, 50, 200, 1),
                tinyRequest(3, 7, 8, 10, 0, 0, 0,
                        0, 24, 50, 200, 1),
                tinyRequest(4, 9, 10, 3.090169943749, 9.510565162952, 0, 0,
                        0, 24, 50, 200, 1),
                tinyRequest(5, 11, 12, -8.090169943749, 5.877852522925, 0, 0,
                        0, 24, 50, 200, 1),
                tinyRequest(6, 13, 14, -8.090169943749, -5.877852522925, 0, 0,
                        0, 24, 50, 200, 1),
                tinyRequest(7, 15, 16, 3.090169943749, -9.510565162952, 0, 0,
                        0, 24, 50, 200, 1));
        return new PDPTWInstance("tiny-default-cut-k3-c5-8", start, end,
                requests, 2.0, 200.0, 5);
    }

    /**
     * Two time-incompatible three-request clusters. Each cluster has a
     * fractional triangle cover of 1.5 pair routes, so the combined root fleet
     * activity is the integer value three while theta remains fractional.
     * Small y offsets remove route-order cost ties that otherwise make the
     * incumbent basis backend-dependent.
     */
    private static PDPTWInstance buildSetOutflowFractionalSixRequestInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 1000, 0, 0);
        Node end = new Node(13, -1, Node.NodeType.DEPOT,
                0, 0, 0, 1000, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 10, 0, 10, 0,
                        0, 14, 20, 1000, 1),
                tinyRequest(1, 3, 4, 10, 1, 10, 1,
                        0, 14, 20, 1000, 1),
                tinyRequest(2, 5, 6, 10, -1, 10, -1,
                        0, 14, 20, 1000, 1),
                tinyRequest(3, 7, 8, -10, 0, -10, 0,
                        0, 14, 20, 1000, 1),
                tinyRequest(4, 9, 10, -10, 1, -10, 1,
                        0, 14, 20, 1000, 1),
                tinyRequest(5, 11, 12, -10, -1, -10, -1,
                        0, 14, 20, 1000, 1));
        return new PDPTWInstance("tiny-set-outflow-fractional-6", start, end,
                requests, 2.0, 1000.0, 4);
    }

    private static PDPTWInstance buildTightFourRequestInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 40, 0, 0);
        Node end = new Node(9, -1, Node.NodeType.DEPOT,
                0, 0, 0, 40, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 1, 0, 2, 0, 0, 8, 2, 15, 3),
                tinyRequest(1, 3, 4, 0, 1, 0, 2, 0, 7, 3, 14, 2),
                tinyRequest(2, 5, 6, 5, 0, 6, 0, 5, 14, 8, 20, 3),
                tinyRequest(3, 7, 8, 0, 5, 0, 6, 6, 15, 9, 22, 2));
        return new PDPTWInstance("tiny-tight-4", start, end, requests,
                4.0, 40.0, 4);
    }

    private static PDPTWInstance buildTwoPathInfeasibleInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 100, 0, 0);
        Node end = new Node(5, -1, Node.NodeType.DEPOT,
                0, 0, 0, 100, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 1, 0, 1, 1, 0, 1, 0, 50, 1),
                tinyRequest(1, 3, 4, -1, 0, -1, 1, 0, 1, 0, 50, 1));
        return new PDPTWInstance("tiny-two-path-infeasible", start, end,
                requests, 10.0, 100.0, 2);
    }

    private static PDPTWInstance buildDurationTwoRequestInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 100, 0, 0);
        Node end = new Node(5, -1, Node.NodeType.DEPOT,
                0, 0, 0, 100, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 1, 0, 2, 0, 0, 100, 0, 100, 1),
                tinyRequest(1, 3, 4, 6, 0, 12, 0, 0, 100, 0, 100, 1));
        return new PDPTWInstance("tiny-duration-2", start, end, requests,
                2.0, 10.0, 2);
    }

    private static PDPTWInstance buildHalfwayDeliveryMergeInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 10, 0, 0);
        Node end = new Node(3, -1, Node.NodeType.DEPOT,
                8, 0, 0, 10, 0, 0);
        List<Request> requests = Collections.singletonList(
                tinyRequest(0, 1, 2, 5, 0, 7, 0,
                        0, 10, 0, 10, 1));
        return new PDPTWInstance("tiny-halfway-delivery-merge", start, end,
                requests, 1.0, 10.0, 1);
    }

    private static PDPTWInstance buildHalfwayPickupMergeInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 10, 0, 0);
        Node end = new Node(3, -1, Node.NodeType.DEPOT,
                8, 0, 0, 10, 0, 0);
        List<Request> requests = Collections.singletonList(
                tinyRequest(0, 1, 2, 6, 0, 7, 0,
                        0, 10, 0, 10, 1));
        return new PDPTWInstance("tiny-halfway-pickup-merge", start, end,
                requests, 1.0, 10.0, 1);
    }

    private static PDPTWInstance buildHalfwayEarlyClosureInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 20, 0, 0);
        Node end = new Node(3, -1, Node.NodeType.DEPOT,
                0, 0, 0, 20, 0, 0);
        List<Request> requests = Collections.singletonList(
                tinyRequest(0, 1, 2, 1, 0, 2, 0,
                        0, 20, 0, 20, 1));
        return new PDPTWInstance("tiny-halfway-early-closure", start, end,
                requests, 1.0, 20.0, 1);
    }

    /**
     * The two single-request routes have nonnegative reduced cost for duals
     * (3.9, 4.2), while the only feasible combined route has reduced cost
     * -0.1. Its last delivery starts at time 16, just beyond the final dynamic
     * half-way point 15, so dynamic pricing must obtain it by a non-depot merge.
     */
    private static PDPTWInstance buildDynamicFinalMergeInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 30, 0, 0);
        Node end = new Node(5, -1, Node.NodeType.DEPOT,
                0, 0, 0, 30, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 1, 0, 2, 0,
                        0, 5, 2, 10, 1),
                tinyRequest(1, 3, 4, 3, 0, 4, 0,
                        10, 15, 16, 24, 1));
        return new PDPTWInstance("tiny-dynamic-final-merge-2", start, end,
                requests, 2.0, 30.0, 1);
    }

    private static PDPTWInstance buildBackwardDurationSlackInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 100, 0, 0);
        Node end = new Node(3, -1, Node.NodeType.DEPOT,
                0, 0, 0, 100, 0, 0);
        List<Request> requests = Collections.singletonList(
                tinyRequest(0, 1, 2, 1, 0, 2, 0,
                        0, 5, 0, 10, 1));
        return new PDPTWInstance("tiny-backward-duration-slack", start, end,
                requests, 1.0, 10.0, 1);
    }

    private static PDPTWInstance buildBackwardDurationDominanceInstance() {
        Node start = new Node(0, -1, Node.NodeType.DEPOT,
                0, 0, 0, 200, 0, 0);
        Node end = new Node(5, -1, Node.NodeType.DEPOT,
                0, 0, 0, 200, 0, 0);
        List<Request> requests = Arrays.asList(
                tinyRequest(0, 1, 2, 1, 0, 2, 0,
                        100, 200, 100, 200, 1),
                tinyRequest(1, 3, 4, 20, 0, 21, 0,
                        0, 200, 0, 200, 1));
        return new PDPTWInstance("tiny-backward-duration-dominance", start, end,
                requests, 1.0, 110.0, 1);
    }

    private static Request tinyRequest(int requestId, int pickupId, int deliveryId,
                                       double pickupX, double pickupY,
                                       double deliveryX, double deliveryY,
                                       double pickupReady, double pickupDue,
                                       double deliveryReady, double deliveryDue,
                                       double load) {
        Node pickup = new Node(pickupId, requestId, Node.NodeType.PICKUP,
                pickupX, pickupY, pickupReady, pickupDue, 1.0, load);
        Node delivery = new Node(deliveryId, requestId, Node.NodeType.DELIVERY,
                deliveryX, deliveryY, deliveryReady, deliveryDue, 1.0, -load);
        return new Request(requestId, pickup, delivery, load);
    }

    private static class TinyRoute {
        final int[] nodes;
        final double cost;
        final int servedMask;

        TinyRoute(int[] nodes, double cost, int servedMask) {
            this.nodes = nodes;
            this.cost = cost;
            this.servedMask = servedMask;
        }

        double reducedCost(double[] requestDuals, double fleetDual) {
            double rc = cost - fleetDual;
            for (int r = 0; r < requestDuals.length; r++) {
                if ((servedMask & (1 << r)) != 0) rc -= requestDuals[r];
            }
            return rc;
        }

        double reducedCost(double[] requestDuals, double fleetDual,
                           List<SubsetRowCut> cuts,
                           List<CutManager.RobustRow> robustRows,
                           List<pdp.branching.BranchingRule> branchingRules,
                           double[] branchingDuals, PDPTWInstance instance) {
            double rc = reducedCost(requestDuals, fleetDual);
            Set<Integer> served = new HashSet<>();
            for (int r = 0; r < requestDuals.length; r++) {
                if ((servedMask & (1 << r)) != 0) served.add(r);
            }
            for (SubsetRowCut cut : cuts) {
                rc += cut.getReducedCostContribution(served);
            }
            for (CutManager.RobustRow row : robustRows) {
                rc += row.getReducedCostContribution(nodes);
            }
            for (int b = 0; b < branchingRules.size(); b++) {
                if (b < branchingDuals.length) {
                    rc -= branchingDuals[b]
                            * branchingRules.get(b).getRouteCoefficient(nodes, instance);
                }
            }
            return rc;
        }
    }

    /** Exact elementary route enumerator independent of the production REF. */
    private static class TinyRouteOracle {
        private static final double EPS = 1e-9;
        private final PDPTWInstance instance;
        private final int numRequests;

        TinyRouteOracle(PDPTWInstance instance) {
            this.instance = instance;
            this.numRequests = instance.getNumRequests();
            if (numRequests > 8) {
                throw new IllegalArgumentException("tiny oracle supports at most 8 requests");
            }
        }

        List<TinyRoute> enumerateAllRoutes() {
            List<TinyRoute> routes = new ArrayList<>();
            int[] path = new int[2 * numRequests + 2];
            path[0] = instance.getStartDepotIndex();
            double startTime = Math.max(0.0, instance.getStartDepot().getReadyTime());
            dfs(instance.getStartDepotIndex(), startTime, 0.0,
                    0, 0, path, 1, 0.0, routes);
            return routes;
        }

        private void dfs(int current, double time, double load,
                         int pickedMask, int deliveredMask,
                         int[] path, int depth, double cost,
                         List<TinyRoute> routes) {
            if (deliveredMask != 0 && pickedMask == deliveredMask) {
                int end = instance.getEndDepotIndex();
                double endTime = nextServiceStart(current, end, time);
                if (resourceFeasible(end, endTime, load)) {
                    int[] nodes = Arrays.copyOf(path, depth + 1);
                    nodes[depth] = end;
                    routes.add(new TinyRoute(nodes,
                            cost + instance.getTravelTime(current, end)
                                    + instance.getVehicleFixedCost(), deliveredMask));
                }
            }

            for (int r = 0; r < numRequests; r++) {
                int bit = 1 << r;
                if ((pickedMask & bit) == 0) {
                    extend(current, instance.getPickupIndex(r), time, load,
                            pickedMask | bit, deliveredMask,
                            path, depth, cost, routes);
                }
                if ((pickedMask & bit) != 0 && (deliveredMask & bit) == 0) {
                    extend(current, instance.getDeliveryIndex(r), time, load,
                            pickedMask, deliveredMask | bit,
                            path, depth, cost, routes);
                }
            }
        }

        private void extend(int current, int next, double time, double load,
                            int pickedMask, int deliveredMask,
                            int[] path, int depth, double cost,
                            List<TinyRoute> routes) {
            double nextTime = nextServiceStart(current, next, time);
            double nextLoad = load + instance.getNode(next).getLoad();
            if (!resourceFeasible(next, nextTime, nextLoad)) return;
            path[depth] = next;
            dfs(next, nextTime, nextLoad, pickedMask, deliveredMask,
                    path, depth + 1, cost + instance.getTravelTime(current, next), routes);
        }

        TinyRoute evaluateRoute(int[] nodes) {
            if (nodes == null || nodes.length < 4
                    || nodes[0] != instance.getStartDepotIndex()
                    || nodes[nodes.length - 1] != instance.getEndDepotIndex()) {
                return null;
            }
            int pickedMask = 0;
            int deliveredMask = 0;
            double time = Math.max(0.0, instance.getStartDepot().getReadyTime());
            double load = 0.0;
            double cost = 0.0;
            int current = nodes[0];
            for (int i = 1; i < nodes.length; i++) {
                int next = nodes[i];
                if (next < 0 || next >= instance.getNumNodes()) return null;
                boolean isLast = i == nodes.length - 1;
                if (isLast) {
                    if (next != instance.getEndDepotIndex()
                            || pickedMask == 0 || pickedMask != deliveredMask) return null;
                } else {
                    if (next == instance.getStartDepotIndex()
                            || next == instance.getEndDepotIndex()) return null;
                    Node node = instance.getNode(next);
                    int r = node.getRequestId();
                    if (r < 0 || r >= numRequests) return null;
                    int bit = 1 << r;
                    if (node.isPickup()) {
                        if ((pickedMask & bit) != 0) return null;
                        pickedMask |= bit;
                    } else if (node.isDelivery()) {
                        if ((pickedMask & bit) == 0 || (deliveredMask & bit) != 0) return null;
                        deliveredMask |= bit;
                    } else {
                        return null;
                    }
                }

                double nextTime = nextServiceStart(current, next, time);
                double nextLoad = load + instance.getNode(next).getLoad();
                if (!resourceFeasible(next, nextTime, nextLoad)) return null;
                cost += instance.getTravelTime(current, next);
                current = next;
                time = nextTime;
                load = nextLoad;
            }
            if (Math.abs(load) > EPS) return null;
            return new TinyRoute(nodes.clone(),
                    cost + instance.getVehicleFixedCost(), deliveredMask);
        }

        private double nextServiceStart(int current, int next, double currentTime) {
            double arrival = currentTime + instance.getNode(current).getServiceTime()
                    + instance.getTravelTime(current, next);
            return Math.max(arrival, instance.getNode(next).getReadyTime());
        }

        private boolean resourceFeasible(int node, double time, double load) {
            if (time > instance.getNode(node).getDueTime() + EPS) return false;
            if (load < -EPS || load > instance.getVehicleCapacity() + EPS) return false;
            double maxDuration = instance.getMaxRouteDuration();
            return maxDuration <= EPS
                    || time - instance.getStartDepot().getReadyTime() <= maxDuration + EPS;
        }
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

        double currentRmpObjective = cg.getObjectiveValue();
        double provenLowerBound = cg.getLowerBoundValue();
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
        System.out.printf("  Current RMP objective: %.4f%n", currentRmpObjective);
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
            System.out.printf("  Pricing strategy: %s, dominance=%s/%s, halfway=%s, "
                            + "bounds=%s..%s, updates=%d/%d, directions=%d/%d, ties=%d, "
                            + "boundaryAccepted=%d/%d, "
                            + "forwardMergeCandidates=%d%n",
                    pricing.getStats().getPricingStrategy(),
                    pricing.getStats().getForwardDominanceMode(),
                    pricing.getStats().getBackwardDominanceMode(),
                    Double.isFinite(pricing.getStats().getHalfwayTime())
                            ? String.format("%.3f", pricing.getStats().getHalfwayTime())
                            : "n/a",
                    Double.isFinite(pricing.getStats().getBackwardHalfwayBoundary())
                            ? String.format("%.3f", pricing.getStats().getBackwardHalfwayBoundary())
                            : "n/a",
                    Double.isFinite(pricing.getStats().getForwardHalfwayBoundary())
                            ? String.format("%.3f", pricing.getStats().getForwardHalfwayBoundary())
                            : "n/a",
                    pricing.getStats().getForwardHalfwayUpdates(),
                    pricing.getStats().getBackwardHalfwayUpdates(),
                    pricing.getStats().getForwardDirectionSelections(),
                    pricing.getStats().getBackwardDirectionSelections(),
                    pricing.getStats().getDirectionSelectionTies(),
                    pricing.getStats().getForwardBoundaryLabelsAccepted(),
                    pricing.getStats().getBackwardBoundaryLabelsAccepted(),
                    pricing.getStats().getForwardMergeCandidates());
        }
        System.out.printf("  CG iterations: %d, pricing calls: %d, real columns: %d (of %d total)%n",
                iterations, pricingCalls, realColumns, allCols.size());
        System.out.printf("  Reduced-cost audit mismatches: %d%n", auditMismatch);
        System.out.printf("  Positive artificial variables: %d (mass=%.9g)%n",
                positiveArtificial, positiveArtificialMass);
        System.out.printf("  Proven LP lower bound: %s%n",
                cg.isLowerBoundProven() ? String.format("%.4f", provenLowerBound) : "unavailable");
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
            if (provenLowerBound > trivialUB + 1e-6) {
                System.out.println("  [FAIL] proven LP bound exceeds trivial UB");
                allOk = false;
            } else {
                System.out.println("  [OK]   proven LP bound <= trivial UB");
            }

            if (provenLowerBound > heurCost + 1e-6) {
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
