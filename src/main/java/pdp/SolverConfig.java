package pdp;

import pdp.data.PDPTWInstance;

import java.util.Locale;

/**
 * Central default JVM system properties for the PDPTW solver pipeline.
 * Main and Verify call {@link #applyDefaults()} at startup so behaviour is consistent.
 */
public final class SolverConfig {

    public static final String ENGINEERING_PROFILE = "ENGINEERING_DEFAULT";
    public static final String PAPER_EXACT_PROFILE = "PAPER_EXACT_BCP";
    public static final int PAPER_EXACT_MAX_BRANCH_NODES = Integer.MAX_VALUE;
    public static final double PAPER_EXACT_TIME_LIMIT_SECONDS = 3600.0;
    public static final double RC_VEHICLE_FIXED_COST = 10_000.0;

    public enum PaperInstanceGroup {
        UNSPECIFIED,
        RC,
        RC_PLUS,
        LL,
        RC_REVERSE,
        RC_PLUS_REVERSE,
        LL_REVERSE;

        public boolean usesVehicleBranchBeforeCuts() {
            return this == RC || this == RC_PLUS
                    || this == RC_REVERSE || this == RC_PLUS_REVERSE;
        }

        public boolean usesRcPlusRelaxation() {
            return this == RC_PLUS || this == RC_PLUS_REVERSE;
        }

        public boolean usesReversedInput() {
            return this == RC_REVERSE || this == RC_PLUS_REVERSE || this == LL_REVERSE;
        }

        public double vehicleFixedCost() {
            return usesVehicleBranchBeforeCuts() ? RC_VEHICLE_FIXED_COST : 0.0;
        }

        public static PaperInstanceGroup parse(String value) {
            if (value == null || value.isBlank()) return UNSPECIFIED;
            String normalized = value.trim().toUpperCase(Locale.ROOT)
                    .replace("RC+", "RC_PLUS").replace('-', '_');
            return PaperInstanceGroup.valueOf(normalized);
        }
    }

    private SolverConfig() {}

    /** Apply default tuning properties only when not already set on the command line. */
    public static void applyDefaults() {
        setDefault("pdp.solver.profile", ENGINEERING_PROFILE);
        setDefault("pdp.paper.instanceGroup", PaperInstanceGroup.UNSPECIFIED.name());
        setDefault("pdp.branching.nodeSelection", "BEST_BOUND");
        setDefault("pdp.pricing.strategy", "BIDIRECTIONAL_STATIC");
        setDefault("pdp.pricing.srDominance", "TAILORED");
        setDefault("pdp.pricing.timeLimitMs", "20000");
        setDefault("pdp.pricing.maxLabels", "200000");
        setDefault("pdp.pricing.mergeTimeLimitMs", "8000");
        setDefault("pdp.pricing.maxMergePairs", "30000000");
        setDefault("pdp.pricing.maxRoutesPerIter", "500");
        setDefault("pdp.pricing.heuristic.enabled", "false");
        setDefault("pdp.pricing.heuristic.maxArcsPerNode", "8");
        setDefault("pdp.pricing.heuristic.ignoreOpen", "false");
        setDefault("pdp.cuts.twoPath.randomSeed", "2009");
        setDefault("pdp.cuts.twoPath.trialsPerStart", "1");
        setDefault("pdp.cuts.twoPath.noiseMax", "0.0");
        setDefault("pdp.cuts.twoPath.maxStates", "500000");
        setDefault("pdp.cg.maxIterations", "500");
    }

    /** Exact elementary BCP defaults matching the paper-facing implementation path. */
    public static void applyPaperExactProfile() {
        System.setProperty("pdp.solver.profile", PAPER_EXACT_PROFILE);
        setDefault("pdp.branching.nodeSelection", "DEPTH_FIRST");
        setDefault("pdp.pricing.strategy", "BIDIRECTIONAL_DYNAMIC");
        setDefault("pdp.pricing.srDominance", "TAILORED");
        setDefault("pdp.pricing.timeLimitMs", "-1");
        setDefault("pdp.pricing.maxLabels", "0");
        setDefault("pdp.pricing.mergeTimeLimitMs", "-1");
        setDefault("pdp.pricing.maxMergePairs", "0");
        setDefault("pdp.pricing.maxRoutesPerIter", "0");
        setDefault("pdp.pricing.heuristic.enabled", "true");
        setDefault("pdp.pricing.heuristic.maxArcsPerNode", "8");
        setDefault("pdp.pricing.heuristic.ignoreOpen", "true");
        setDefault("pdp.cuts.twoPath.randomSeed", "2009");
        setDefault("pdp.cuts.twoPath.trialsPerStart", "5");
        setDefault("pdp.cuts.twoPath.noiseMax", "0.3");
        setDefault("pdp.cuts.twoPath.maxStates", "500000");
        setDefault("pdp.cg.maxIterations", Integer.toString(Integer.MAX_VALUE));
    }

    /** Conservative defaults for Verify (shorter budget, still meaningful on large instances). */
    public static void applyVerifyDefaults() {
        setDefault("pdp.solver.profile", "VERIFY");
        setDefault("pdp.branching.nodeSelection", "BEST_BOUND");
        setDefault("pdp.pricing.strategy", "BIDIRECTIONAL_STATIC");
        setDefault("pdp.pricing.srDominance", "TAILORED");
        setDefault("pdp.pricing.timeLimitMs", "5000");
        setDefault("pdp.pricing.maxLabels", "6000");
        setDefault("pdp.pricing.mergeTimeLimitMs", "8000");
        setDefault("pdp.pricing.maxMergePairs", "30000000");
        setDefault("pdp.pricing.maxRoutesPerIter", "500");
        setDefault("pdp.pricing.heuristic.enabled", "false");
        setDefault("pdp.pricing.heuristic.maxArcsPerNode", "8");
        setDefault("pdp.pricing.heuristic.ignoreOpen", "false");
        setDefault("pdp.cuts.twoPath.randomSeed", "2009");
        setDefault("pdp.cuts.twoPath.trialsPerStart", "1");
        setDefault("pdp.cuts.twoPath.noiseMax", "0.0");
        setDefault("pdp.cuts.twoPath.maxStates", "500000");
        setDefault("pdp.cg.maxIterations", "12");
    }

    public static boolean isPaperExactProfile() {
        return PAPER_EXACT_PROFILE.equalsIgnoreCase(
                System.getProperty("pdp.solver.profile", ENGINEERING_PROFILE));
    }

    public static String currentProfile() {
        return System.getProperty("pdp.solver.profile", ENGINEERING_PROFILE);
    }

    public static PaperInstanceGroup currentPaperInstanceGroup() {
        return PaperInstanceGroup.parse(System.getProperty(
                "pdp.paper.instanceGroup", PaperInstanceGroup.UNSPECIFIED.name()));
    }

    public static PaperInstanceGroup inferPaperInstanceGroup(String filePath) {
        if (filePath == null || filePath.isBlank()) return PaperInstanceGroup.UNSPECIFIED;
        String normalized = filePath.replace('\\', '/').toLowerCase(Locale.ROOT);
        String name = normalized.substring(normalized.lastIndexOf('/') + 1);
        boolean reverse = name.contains("_reverse");
        if (name.matches("^(aa|bb|cc|dd)(30|35|40|45|50|55|60|65|70|75)"
                + "(?:_[0-9]+(?:v[0-9]+)?)?(?:_reverse)?\\.ll$")) {
            return reverse ? PaperInstanceGroup.RC_REVERSE : PaperInstanceGroup.RC;
        }
        if (name.matches("^(lc|lr|lrc)[0-9]{3}(?:_reverse)?\\.txt$")) {
            return reverse ? PaperInstanceGroup.LL_REVERSE : PaperInstanceGroup.LL;
        }
        return PaperInstanceGroup.UNSPECIFIED;
    }

    public static String configurationLine(boolean branchAndPrice, boolean cuts,
                                           boolean robustCuts, boolean ngRoutes, int ngK,
                                           int maxBranchNodes, double timeLimitSeconds) {
        return configurationLine(branchAndPrice, cuts, robustCuts, ngRoutes, ngK,
                maxBranchNodes, timeLimitSeconds, currentPaperInstanceGroup());
    }

    public static String configurationLine(boolean branchAndPrice, boolean cuts,
                                           boolean robustCuts, boolean ngRoutes, int ngK,
                                           int maxBranchNodes, double timeLimitSeconds,
                                           PaperInstanceGroup paperInstanceGroup) {
        PaperInstanceGroup group = paperInstanceGroup == null
                ? PaperInstanceGroup.UNSPECIFIED : paperInstanceGroup;
        return configurationLine(branchAndPrice, cuts, robustCuts, ngRoutes, ngK,
                maxBranchNodes, timeLimitSeconds, group, group.vehicleFixedCost());
    }

    public static String configurationLine(boolean branchAndPrice, boolean cuts,
                                           boolean robustCuts, boolean ngRoutes, int ngK,
                                           int maxBranchNodes, double timeLimitSeconds,
                                           PaperInstanceGroup paperInstanceGroup,
                                           double vehicleFixedCost) {
        PaperInstanceGroup group = paperInstanceGroup == null
                ? PaperInstanceGroup.UNSPECIFIED : paperInstanceGroup;
        return configurationLine(branchAndPrice, cuts, robustCuts, ngRoutes, ngK,
                maxBranchNodes, timeLimitSeconds, group, vehicleFixedCost,
                false);
    }

    public static String configurationLine(boolean branchAndPrice, boolean cuts,
                                           boolean robustCuts, boolean ngRoutes, int ngK,
                                           int maxBranchNodes, double timeLimitSeconds,
                                           PaperInstanceGroup paperInstanceGroup,
                                           double vehicleFixedCost,
                                           boolean rcPlusDerived) {
        String timeLimit = Double.isInfinite(timeLimitSeconds)
                ? "INF" : String.format(Locale.ROOT, "%.9g", timeLimitSeconds);
        PaperInstanceGroup group = paperInstanceGroup == null
                ? PaperInstanceGroup.UNSPECIFIED : paperInstanceGroup;
        boolean heuristicPricing = Boolean.parseBoolean(
                System.getProperty("pdp.pricing.heuristic.enabled", "false"));
        boolean heuristicIgnoreOpen = Boolean.parseBoolean(
                System.getProperty("pdp.pricing.heuristic.ignoreOpen", "false"));
        boolean paperIgnoreOpen = heuristicPricing && heuristicIgnoreOpen;
        String pricingPipeline = heuristicPricing
                ? "ARC_REDUCED_THEN_EXACT" : "EXACT_ONLY";
        return String.format(Locale.ROOT,
                "SOLVER_CONFIG,profile=%s,paperGroup=%s,vehicleFixedCost=%.9g,"
                        + "vehicleBranchBeforeCuts=%b,rcPlusDerived=%b,"
                        + "rcPlusDueExtension=%.9g,rcPlusCapacityExtension=%.9g,"
                        + "reverseInput=%b,"
                        + "branchAndPrice=%b,cuts=%b,robustCuts=%b,"
                        + "ngRoutes=%b,ngK=%d,pricingPipeline=%s,heuristicPricing=%b,"
                        + "heuristicMaxArcsPerNode=%s,heuristicIgnoreOpen=%b,"
                        + "paperArcReduced=%b,"
                        + "paperIgnoreOpen=%b,paperHeuristic=%b,"
                        + "pricingStrategy=%s,srDominance=%s,"
                        + "nodeSelection=%s,branchPriority=VEHICLE_THEN_SET_OUTFLOW,"
                        + "cutOrder=RCI_2PATH_SR,"
                        + "twoPathRandomSeed=%s,twoPathTrialsPerStart=%s,"
                        + "twoPathNoiseMax=%s,twoPathNoise=IID_UNIFORM_PER_TRIAL_ARC,"
                        + "twoPathMaxStates=%s,twoPathFlowStop=3.0,"
                        + "pricingTimeLimitMs=%s,maxLabels=%s,"
                        + "mergeTimeLimitMs=%s,maxMergePairs=%s,maxRoutesPerIter=%s,"
                        + "cgMaxIterations=%s,maxBranchNodes=%d,timeLimitSeconds=%s",
                currentProfile(), group, vehicleFixedCost,
                group.usesVehicleBranchBeforeCuts(), rcPlusDerived,
                PDPTWInstance.RC_PLUS_DUE_EXTENSION,
                PDPTWInstance.RC_PLUS_CAPACITY_EXTENSION,
                group.usesReversedInput(),
                branchAndPrice, cuts, robustCuts, ngRoutes, ngK,
                pricingPipeline, heuristicPricing,
                System.getProperty("pdp.pricing.heuristic.maxArcsPerNode", "8"),
                heuristicIgnoreOpen, heuristicPricing, paperIgnoreOpen,
                heuristicPricing && paperIgnoreOpen,
                System.getProperty("pdp.pricing.strategy", "BIDIRECTIONAL_STATIC"),
                System.getProperty("pdp.pricing.srDominance", "TAILORED"),
                System.getProperty("pdp.branching.nodeSelection", "BEST_BOUND"),
                System.getProperty("pdp.cuts.twoPath.randomSeed", "2009"),
                System.getProperty("pdp.cuts.twoPath.trialsPerStart", "5"),
                System.getProperty("pdp.cuts.twoPath.noiseMax", "0.3"),
                System.getProperty("pdp.cuts.twoPath.maxStates", "500000"),
                System.getProperty("pdp.pricing.timeLimitMs", "20000"),
                System.getProperty("pdp.pricing.maxLabels", "200000"),
                System.getProperty("pdp.pricing.mergeTimeLimitMs", "8000"),
                System.getProperty("pdp.pricing.maxMergePairs", "30000000"),
                System.getProperty("pdp.pricing.maxRoutesPerIter", "500"),
                System.getProperty("pdp.cg.maxIterations", "500"),
                maxBranchNodes, timeLimit);
    }

    private static void setDefault(String key, String value) {
        if (System.getProperty(key) == null) {
            System.setProperty(key, value);
        }
    }
}
