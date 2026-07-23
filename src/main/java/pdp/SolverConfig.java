package pdp;

/**
 * Central default JVM system properties for the PDPTW solver pipeline.
 * Main and Verify call {@link #applyDefaults()} at startup so behaviour is consistent.
 */
public final class SolverConfig {

    private SolverConfig() {}

    /** Apply default tuning properties only when not already set on the command line. */
    public static void applyDefaults() {
        setDefault("pdp.pricing.strategy", "BIDIRECTIONAL_STATIC");
        setDefault("pdp.pricing.srDominance", "TAILORED");
        setDefault("pdp.pricing.timeLimitMs", "20000");
        setDefault("pdp.pricing.maxLabels", "200000");
        setDefault("pdp.pricing.mergeTimeLimitMs", "8000");
        setDefault("pdp.pricing.maxMergePairs", "30000000");
        setDefault("pdp.pricing.maxRoutesPerIter", "500");
        setDefault("pdp.cg.maxIterations", "500");
    }

    /** Conservative defaults for Verify (shorter budget, still meaningful on large instances). */
    public static void applyVerifyDefaults() {
        setDefault("pdp.pricing.strategy", "BIDIRECTIONAL_STATIC");
        setDefault("pdp.pricing.srDominance", "TAILORED");
        setDefault("pdp.pricing.timeLimitMs", "5000");
        setDefault("pdp.pricing.maxLabels", "6000");
        setDefault("pdp.pricing.mergeTimeLimitMs", "8000");
        setDefault("pdp.pricing.maxMergePairs", "30000000");
        setDefault("pdp.pricing.maxRoutesPerIter", "500");
        setDefault("pdp.cg.maxIterations", "12");
    }

    private static void setDefault(String key, String value) {
        if (System.getProperty(key) == null) {
            System.setProperty(key, value);
        }
    }
}
