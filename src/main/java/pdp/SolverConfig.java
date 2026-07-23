package pdp;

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

    private SolverConfig() {}

    /** Apply default tuning properties only when not already set on the command line. */
    public static void applyDefaults() {
        setDefault("pdp.solver.profile", ENGINEERING_PROFILE);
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
        setDefault("pdp.cg.maxIterations", "12");
    }

    public static boolean isPaperExactProfile() {
        return PAPER_EXACT_PROFILE.equalsIgnoreCase(
                System.getProperty("pdp.solver.profile", ENGINEERING_PROFILE));
    }

    public static String currentProfile() {
        return System.getProperty("pdp.solver.profile", ENGINEERING_PROFILE);
    }

    public static String configurationLine(boolean branchAndPrice, boolean cuts,
                                           boolean robustCuts, boolean ngRoutes, int ngK,
                                           int maxBranchNodes, double timeLimitSeconds) {
        String timeLimit = Double.isInfinite(timeLimitSeconds)
                ? "INF" : String.format(Locale.ROOT, "%.9g", timeLimitSeconds);
        boolean heuristicPricing = Boolean.parseBoolean(
                System.getProperty("pdp.pricing.heuristic.enabled", "false"));
        boolean heuristicIgnoreOpen = Boolean.parseBoolean(
                System.getProperty("pdp.pricing.heuristic.ignoreOpen", "false"));
        boolean paperIgnoreOpen = heuristicPricing && heuristicIgnoreOpen;
        String pricingPipeline = heuristicPricing
                ? "ARC_REDUCED_THEN_EXACT" : "EXACT_ONLY";
        return String.format(Locale.ROOT,
                "SOLVER_CONFIG,profile=%s,branchAndPrice=%b,cuts=%b,robustCuts=%b,"
                        + "ngRoutes=%b,ngK=%d,pricingPipeline=%s,heuristicPricing=%b,"
                        + "heuristicMaxArcsPerNode=%s,heuristicIgnoreOpen=%b,"
                        + "paperArcReduced=%b,"
                        + "paperIgnoreOpen=%b,paperHeuristic=%b,"
                        + "pricingStrategy=%s,srDominance=%s,"
                        + "nodeSelection=%s,branchPriority=VEHICLE_THEN_SET_OUTFLOW,"
                        + "cutOrder=RCI_2PATH_SR,pricingTimeLimitMs=%s,maxLabels=%s,"
                        + "mergeTimeLimitMs=%s,maxMergePairs=%s,maxRoutesPerIter=%s,"
                        + "cgMaxIterations=%s,maxBranchNodes=%d,timeLimitSeconds=%s",
                currentProfile(), branchAndPrice, cuts, robustCuts, ngRoutes, ngK,
                pricingPipeline, heuristicPricing,
                System.getProperty("pdp.pricing.heuristic.maxArcsPerNode", "8"),
                heuristicIgnoreOpen, heuristicPricing, paperIgnoreOpen,
                heuristicPricing && paperIgnoreOpen,
                System.getProperty("pdp.pricing.strategy", "BIDIRECTIONAL_STATIC"),
                System.getProperty("pdp.pricing.srDominance", "TAILORED"),
                System.getProperty("pdp.branching.nodeSelection", "BEST_BOUND"),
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
