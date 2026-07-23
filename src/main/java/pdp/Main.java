package pdp;

import pdp.data.*;
import pdp.solver.*;
import pdp.cuts.*;

import java.io.*;
import java.util.*;

/**
 * Main entry point for the PDPTW solver with complete algorithm support.
 *
 * Algorithm features based on Gschwind et al. (2018):
 * - Bidirectional labeling with REFs (Section 3)
 * - NG-route relaxation (Section 4.1)
 * - Subset-Row cuts (Section 4.2)
 * - Branch-and-Price (Section 5)
 *
 * Usage:
 *   java pdp.Main [instance_file] [options]
 *   Options:
 *     --paper-exact  Exact paper-facing BCP profile (BP, SR+robust, elementary)
 *     --profile=paper-exact  Alias for --paper-exact
 *     --paper-group=<RC|RC_PLUS|LL|RC_REVERSE|RC_PLUS_REVERSE|LL_REVERSE>
 *     --bp           Enable Branch-and-Price (default: LP only)
 *     --nocuts       Disable Subset-Row cuts
 *     --robust       Enable rounded-capacity robust-cut separation
 *     --nong         Disable NG-route relaxation
 *     --ngk=<int>    NG-set size (default: 6)
 *     --pricing=<full|static|static-sw|dynamic|dynamic-sw|forward|backward>
 *                    Pricing strategy (default: static)
 *     --nodes=<int>  Max B&B nodes (default: 100)
 *     --time=<sec>   Time limit in seconds (default: 300)
 *     --depth-first  Explore the deepest open B&P node first
 *     --best-bound   Explore the open node with the lowest LP bound first
 */
public class Main {

    public static void main(String[] args) {
        boolean paperExact = Arrays.stream(args).anyMatch(arg ->
                "--paper-exact".equals(arg) || "--profile=paper-exact".equals(arg));
        if (paperExact) SolverConfig.applyPaperExactProfile();
        else SolverConfig.applyDefaults();
        // Parse options
        String instanceFile = null;
        boolean branchAndPrice = paperExact;
        boolean enableCuts = true;
        boolean enableRobustCuts = paperExact;
        boolean enableNGRoutes = !paperExact;
        int ngKSize = 6;
        int maxBranchNodes = paperExact
                ? SolverConfig.PAPER_EXACT_MAX_BRANCH_NODES : 100;
        double timeLimit = paperExact
                ? SolverConfig.PAPER_EXACT_TIME_LIMIT_SECONDS : 300.0;
        SolverConfig.PaperInstanceGroup paperInstanceGroup =
                SolverConfig.PaperInstanceGroup.UNSPECIFIED;

        int optionStart = 0;
        if (args.length > 0 && !args[0].startsWith("--")) {
            instanceFile = args[0];
            optionStart = 1;
        }
        for (int i = optionStart; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--paper-exact", "--profile=paper-exact" -> { }
                case "--bp" -> branchAndPrice = true;
                case "--nocuts" -> enableCuts = false;
                case "--robust" -> enableRobustCuts = true;
                case "--nong" -> enableNGRoutes = false;
                case "--depth-first" -> System.setProperty(
                        "pdp.branching.nodeSelection", "DEPTH_FIRST");
                case "--best-bound" -> System.setProperty(
                        "pdp.branching.nodeSelection", "BEST_BOUND");
                default -> {
                    if (arg.startsWith("--ngk=")) {
                        ngKSize = Integer.parseInt(arg.substring(6));
                    } else if (arg.startsWith("--pricing=")) {
                        String mode = arg.substring(10).trim().toLowerCase(Locale.ROOT);
                        if (paperExact && "full".equals(mode)) {
                            throw new IllegalArgumentException(
                                    "paper-exact accepts the six paper strategies only; "
                                            + "full is a diagnostic baseline");
                        }
                        switch (mode) {
                            case "full" -> System.setProperty(
                                    "pdp.pricing.strategy", "BIDIRECTIONAL_FULL");
                            case "static" -> System.setProperty(
                                    "pdp.pricing.strategy", "BIDIRECTIONAL_STATIC");
                            case "static-sw" -> System.setProperty(
                                    "pdp.pricing.strategy", "BIDIRECTIONAL_STATIC_SW");
                            case "dynamic" -> System.setProperty(
                                    "pdp.pricing.strategy", "BIDIRECTIONAL_DYNAMIC");
                            case "dynamic-sw" -> System.setProperty(
                                    "pdp.pricing.strategy", "BIDIRECTIONAL_DYNAMIC_SW");
                            case "forward" -> System.setProperty(
                                    "pdp.pricing.strategy", "FORWARD_ONLY");
                            case "backward" -> System.setProperty(
                                    "pdp.pricing.strategy", "BACKWARD_ONLY");
                            default -> throw new IllegalArgumentException(
                                    "Unsupported pricing strategy: " + mode
                                            + " (expected full, static, static-sw, dynamic, dynamic-sw, "
                                            + "forward or backward)");
                        }
                    } else if (arg.startsWith("--nodes=")) {
                        maxBranchNodes = Integer.parseInt(arg.substring(8));
                    } else if (arg.startsWith("--time=")) {
                        timeLimit = Double.parseDouble(arg.substring(7));
                    } else if (arg.startsWith("--paper-group=")) {
                        paperInstanceGroup = SolverConfig.PaperInstanceGroup.parse(
                                arg.substring("--paper-group=".length()));
                    } else {
                        throw new IllegalArgumentException("Unknown option: " + arg);
                    }
                }
            }
        }
        if (paperExact && !enableCuts) {
            throw new IllegalArgumentException(
                    "paper-exact requires Subset-Row and robust cut separation");
        }
        if (paperExact && !"TAILORED".equalsIgnoreCase(
                System.getProperty("pdp.pricing.srDominance", "TAILORED"))) {
            throw new IllegalArgumentException(
                    "paper-exact requires TAILORED subset-row dominance");
        }

        if (instanceFile != null) {
            solveFromFile(instanceFile, branchAndPrice, enableCuts,
                    enableRobustCuts, enableNGRoutes, ngKSize, maxBranchNodes, timeLimit,
                    paperInstanceGroup);
        } else {
            // If a PDPTW_instances folder exists in the project root, run all instances
            File instDir = new File("PDPTW_instances");
            if (instDir.exists() && instDir.isDirectory()) {
                System.out.println("Found PDPTW_instances folder. Running all instances inside...");
                runInstancesFolder(instDir, branchAndPrice, enableCuts, enableRobustCuts,
                        enableNGRoutes, ngKSize, maxBranchNodes, timeLimit,
                        paperInstanceGroup);
            } else {
                runDemo(branchAndPrice, enableCuts, enableRobustCuts, enableNGRoutes, ngKSize);
            }
        }
    }

    private static void runInstancesFolder(File folder, boolean branchAndPrice, boolean enableCuts,
                                           boolean enableRobustCuts, boolean enableNGRoutes,
                                           int ngKSize, int maxBranchNodes, double timeLimit,
                                           SolverConfig.PaperInstanceGroup paperInstanceGroup) {
        List<File> toProcess = new ArrayList<>();
        collectInstanceFiles(folder, toProcess);
        for (File f : toProcess) {
            System.out.println("\n=== Running instance: " + f.getAbsolutePath() + " ===\n");
            solveFromFile(f.getAbsolutePath(), branchAndPrice, enableCuts, enableRobustCuts,
                    enableNGRoutes, ngKSize, maxBranchNodes, timeLimit,
                    paperInstanceGroup);
        }
    }

    private static void collectInstanceFiles(File folder, List<File> out) {
        File[] sub = folder.listFiles();
        if (sub == null) return;
        for (File f : sub) {
            if (f.isDirectory()) {
                collectInstanceFiles(f, out);
            } else if (f.isFile()) {
                String name = f.getName().toLowerCase();
                // Li & Lim: lc101.txt, lr102.txt, lrc103.txt
                if (name.matches("^[a-z]{1,3}\\d{3}\\.txt$") && !name.endsWith("_reverse.txt")) {
                    out.add(f);
                }
                // RC converted instances: AA30_12.ll, probe18.ll, t_AA30_12.ll, etc.
                else if (name.endsWith(".ll")) {
                    out.add(f);
                }
            }
        }
    }

    private static void solveFromFile(String filePath, boolean bp, boolean cuts,
                                       boolean robustCuts, boolean ng, int ngK,
                                       int maxNodes, double timeLim,
                                       SolverConfig.PaperInstanceGroup requestedGroup) {
        try {
            System.out.println("Loading instance from: " + filePath);
            // Quick sanity check: skip files that are solver outputs (start with 'Instance:' or 'PDPTW SOLUTION')
            try (BufferedReader br = new BufferedReader(new FileReader(filePath))) {
                String line;
                int checked = 0;
                boolean looksLikeInstance = false;
                while ((line = br.readLine()) != null && checked < 20) {
                    line = line.trim();
                    if (line.isEmpty()) continue;
                    checked++;
                    // if a line contains at least 3 numbers, it's likely an instance data line
                    int numbers = 0;
                    for (String tok : line.split("\\s+")) {
                        if (tok.matches("[-+]?\\d+(\\.\\d+)?")) numbers++;
                    }
                    if (numbers >= 3) {
                        looksLikeInstance = true;
                        break;
                    }
                }
                if (!looksLikeInstance) {
                    System.out.println("  Skipping file (doesn't look like an instance): " + filePath);
                    return;
                }
            }
            SolverConfig.PaperInstanceGroup effectiveGroup = requestedGroup;
            if (effectiveGroup == SolverConfig.PaperInstanceGroup.UNSPECIFIED
                    && SolverConfig.isPaperExactProfile()) {
                effectiveGroup = SolverConfig.inferPaperInstanceGroup(filePath);
                if (effectiveGroup != SolverConfig.PaperInstanceGroup.UNSPECIFIED) {
                    System.out.println("[Paper profile] inferred instance group "
                            + effectiveGroup + " from path: " + filePath);
                }
            }

            PDPTWInstance instance = applyPaperInstanceGroup(
                    PDPTWInstance.loadFromFile(filePath), effectiveGroup);
            System.out.println("Loaded: " + instance);

            PDPTWSolver solver = new PDPTWSolver(instance);
            solver.setPaperInstanceGroup(effectiveGroup);
            solver.setEnableBranchAndPrice(bp);
            solver.setEnableCuts(cuts);
            solver.setEnableRobustCuts(robustCuts);
            solver.setEnableNGRoutes(ng);
            solver.setNgKSize(ngK);
            solver.setMaxBranchNodes(maxNodes);
            solver.setTimeLimit(timeLim);

            Solution solution = solver.solve();

            String outputPath = filePath + ".solution.txt";
            try (PrintWriter out = new PrintWriter(outputPath)) {
                out.println(SolverConfig.configurationLine(
                        solver.isBranchAndPriceEnabled(), solver.areCutsEnabled(),
                         solver.areRobustCutsEnabled(), solver.areNGRoutesEnabled(),
                         ngK, solver.getMaxBranchNodes(), solver.getTimeLimit(),
                         solver.getPaperInstanceGroup(), instance.getVehicleFixedCost(),
                         instance.isRcPlusDerived()));
                out.println(solution);
            }
            System.out.println("\nSolution saved to: " + outputPath);

        } catch (IOException e) {
            System.err.println("Error: " + e.getMessage());
            e.printStackTrace();
        }
    }

    static PDPTWInstance applyPaperInstanceGroup(
            PDPTWInstance instance, SolverConfig.PaperInstanceGroup paperInstanceGroup) {
        SolverConfig.PaperInstanceGroup group = paperInstanceGroup == null
                ? SolverConfig.PaperInstanceGroup.UNSPECIFIED : paperInstanceGroup;
        PDPTWInstance prepared = group.usesRcPlusRelaxation()
                ? instance.withRcPlusData() : instance;
        return prepared.withVehicleFixedCost(group.vehicleFixedCost());
    }

    private static void runDemo(boolean branchAndPrice, boolean enableCuts,
                                boolean enableRobustCuts, boolean enableNGRoutes, int ngKSize) {
        System.out.println("╔══════════════════════════════════════════════╗");
        System.out.println("║  PDPTW Demo - Full Algorithm Implementation ║");
        System.out.println("║  Gschwind, Irnich, Rothenbächer, Tilk 2018  ║");
        System.out.println("╚══════════════════════════════════════════════╝");
        System.out.println();
        System.out.println("Algorithm Features:");
        System.out.println("  [YES] Bidirectional Labeling (Sections 3.1-3.4)");
        System.out.println("  [" + (enableNGRoutes ? "YES" : " NO") + "] NG-Route Relaxation (Section 4.1, K=" + ngKSize + ")");
        System.out.println("  [" + (enableCuts ? "YES" : " NO") + "] Subset-Row Cuts (Section 4.2)");
        System.out.println("  [" + (branchAndPrice ? "YES" : " NO") + "] Branch-and-Price (Section 5)");
        System.out.println();

        // Create example instance: 3 requests with specific NG-neighbors
        Node depotStart = new Node(0, -1, Node.NodeType.DEPOT, 50, 50, 0, 200, 0, 0);
        Node depotEnd = new Node(1, -1, Node.NodeType.DEPOT, 50, 50, 0, 200, 0, 0);

        // Request 0: pickup near NW, delivery near NE
        Node p0 = new Node(2, 0, Node.NodeType.PICKUP, 20, 20, 0, 100, 10, 5);
        Node d0 = new Node(3, 0, Node.NodeType.DELIVERY, 80, 20, 20, 180, 10, -5);
        Request r0 = new Request(0, p0, d0, 5);

        // Request 1: pickup near SW, delivery near SE
        Node p1 = new Node(4, 1, Node.NodeType.PICKUP, 20, 80, 0, 100, 10, 4);
        Node d1 = new Node(5, 1, Node.NodeType.DELIVERY, 80, 80, 20, 180, 10, -4);
        Request r1 = new Request(1, p1, d1, 4);

        // Request 2: pickup near center, delivery near center (cross pattern)
        Node p2 = new Node(6, 2, Node.NodeType.PICKUP, 40, 40, 5, 95, 10, 3);
        Node d2 = new Node(7, 2, Node.NodeType.DELIVERY, 60, 60, 25, 185, 10, -3);
        Request r2 = new Request(2, p2, d2, 3);

        List<Request> requests = Arrays.asList(r0, r1, r2);
        double vehicleCapacity = 8.0; // Tight capacity to force multiple vehicles
        double maxRouteDuration = 250.0;
        int numVehicles = 3;

        PDPTWInstance instance = new PDPTWInstance(
                "Demo_3req", depotStart, depotEnd, requests,
                vehicleCapacity, maxRouteDuration, numVehicles);

        PDPTWSolver solver = new PDPTWSolver(instance);
        solver.setEnableBranchAndPrice(branchAndPrice);
        solver.setEnableCuts(enableCuts);
        solver.setEnableRobustCuts(enableRobustCuts);
        solver.setEnableNGRoutes(enableNGRoutes);
        solver.setNgKSize(ngKSize);
        solver.setMaxBranchNodes(50);
        solver.setTimeLimit(120.0);

        solver.solve();
    }
}
