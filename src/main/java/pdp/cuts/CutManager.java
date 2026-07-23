package pdp.cuts;

import pdp.colgen.Column;
import pdp.data.PDPTWInstance;

import java.util.*;

/**
 * Manages generation, separation and lifecycle of Subset-Row (SR) cuts within
 * the column-generation framework (Section 4.2 of Gschwind et al. 2018).
 *
 * Separation enumerates the paper's SR(U) family with |U|=3 and l=2, ranks
 * violated candidates deterministically, and keeps at most 60 active cuts.
 * The pricing subproblem queries the active cuts through {@link #getCuts()}
 * and uses their duals (&sigma;) to penalise routes accordingly.
 */
public class CutManager {

    public static final int DEFAULT_MAX_CUTS = 60;
    public static final int DEFAULT_MAX_ROBUST_ROWS = 60;
    private static final double TWO_PATH_FLOW_STOP = 3.0;
    private static final long DEFAULT_TWO_PATH_RANDOM_SEED = 2009L;
    private static final int DEFAULT_TWO_PATH_TRIALS_PER_START = 1;
    private static final double DEFAULT_TWO_PATH_NOISE_MAX = 0.0;
    private static final int DEFAULT_TWO_PATH_MAX_STATES = 500_000;

    private final PDPTWInstance instance;
    private final int numRequests;

    private final List<SubsetRowCut> cuts;
    private final List<RobustRow> robustRows;
    private int nextCutId;

    private final int maxSubsetSize;
    private final int maxCuts;
    private final int maxRobustRows;
    private final double violationThreshold;
    private int separationRounds;
    private int robustSeparationRounds;
    private int twoPathSeparationRounds;
    private int nextRobustRowId;
    private final long twoPathRandomSeed;
    private final int twoPathTrialsPerStart;
    private final double twoPathNoiseMax;
    private final int twoPathMaxStates;
    private final Map<String, TwoPathFeasibility> twoPathFeasibilityCache;
    private TwoPathSeparationStats lastTwoPathSeparationStats;

    public CutManager(PDPTWInstance instance) {
        this(instance, 3, 1e-3, DEFAULT_MAX_CUTS);
    }

    public CutManager(PDPTWInstance instance, int maxSubsetSize, double violationThreshold) {
        this(instance, maxSubsetSize, violationThreshold, DEFAULT_MAX_CUTS);
    }

    public CutManager(PDPTWInstance instance, int maxSubsetSize,
                      double violationThreshold, int maxCuts) {
        this.instance = instance;
        this.numRequests = instance.getNumRequests();
        this.maxSubsetSize = maxSubsetSize;
        this.violationThreshold = violationThreshold;
        this.maxCuts = Math.max(0, maxCuts);
        this.maxRobustRows = DEFAULT_MAX_ROBUST_ROWS;
        this.cuts = new ArrayList<>();
        this.robustRows = new ArrayList<>();
        this.nextCutId = 0;
        this.separationRounds = 0;
        this.robustSeparationRounds = 0;
        this.twoPathSeparationRounds = 0;
        this.nextRobustRowId = 0;
        this.twoPathRandomSeed = longProperty(
                "pdp.cuts.twoPath.randomSeed", DEFAULT_TWO_PATH_RANDOM_SEED);
        this.twoPathTrialsPerStart = positiveIntProperty(
                "pdp.cuts.twoPath.trialsPerStart", DEFAULT_TWO_PATH_TRIALS_PER_START);
        this.twoPathNoiseMax = nonNegativeDoubleProperty(
                "pdp.cuts.twoPath.noiseMax", DEFAULT_TWO_PATH_NOISE_MAX);
        this.twoPathMaxStates = nonNegativeIntProperty(
                "pdp.cuts.twoPath.maxStates", DEFAULT_TWO_PATH_MAX_STATES);
        this.twoPathFeasibilityCache = new HashMap<>();
        this.lastTwoPathSeparationStats = TwoPathSeparationStats.empty(
                twoPathRandomSeed, twoPathTrialsPerStart,
                twoPathNoiseMax, twoPathMaxStates);
    }

    public List<SubsetRowCut> getCuts() { return Collections.unmodifiableList(cuts); }

    /** Rows whose coefficients are defined on directed route arcs. */
    public List<RobustRow> getRobustRows() {
        return Collections.unmodifiableList(robustRows);
    }

    public void addRobustRow(RobustRow row) {
        Objects.requireNonNull(row, "row");
        for (RobustRow existing : robustRows) {
            if (existing.equals(row)) {
                existing.mergeCertificationConservatively(row);
                return;
            }
        }
        robustRows.add(row);
    }

    public int addRobustRows(Collection<RobustRow> rows) {
        if (rows == null) return 0;
        int added = 0;
        for (RobustRow row : rows) {
            int before = robustRows.size();
            addRobustRow(row);
            if (robustRows.size() > before) added++;
        }
        return added;
    }

    /**
     * Deterministic constructive separation for rounded-capacity inequalities.
     * This method is intentionally separate from the default SR loop because
     * the paper describes the robust separation as a heuristic rather than a
     * uniquely reproducible exhaustive procedure.
     */
    public List<RobustRow> separateRoundedCapacityCuts(List<Column> columns,
                                                        double[] solution) {
        List<RobustRow> newRows = new ArrayList<>();
        if (columns == null || solution == null || solution.length == 0
                || robustRows.size() >= maxRobustRows) return newRows;
        robustSeparationRounds++;

        int lastCustomer = instance.getNumNodes() - 1;
        List<RobustCandidate> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (int seed = 1; seed < lastCustomer; seed++) {
            BitSet set = new BitSet(instance.getNumNodes());
            set.set(seed);
            growRoundedCapacityCandidate(set, columns, solution, candidates, seen);
        }
        for (int r = 0; r < numRequests; r++) {
            BitSet set = new BitSet(instance.getNumNodes());
            set.set(instance.getPickupIndex(r));
            set.set(instance.getDeliveryIndex(r));
            growRoundedCapacityCandidate(set, columns, solution, candidates, seen);
        }

        candidates.sort(Comparator
                .comparingDouble(RobustCandidate::violation).reversed()
                .thenComparing(RobustCandidate::key));
        int remaining = maxRobustRows - robustRows.size();
        for (int i = 0; i < candidates.size() && newRows.size() < remaining; i++) {
            RobustCandidate candidate = candidates.get(i);
            RobustRow row = RobustRow.certifiedArcAdditive(
                    nextRobustRowId++, "RCI", RobustRow.Sense.GE,
                    candidate.arcCoefficients(), candidate.rhs());
            if (!robustRows.contains(row)) {
                robustRows.add(row);
                newRows.add(row);
            }
        }

        if (!newRows.isEmpty()) {
            System.out.printf("  [RobustCuts] Round %d: added %d rounded-capacity rows "
                            + "(total %d)%n",
                    robustSeparationRounds, newRows.size(), robustRows.size());
        }
        return newRows;
    }

    /**
     * Randomized greedy two-path separation from Ropke and Cordeau (2009).
     * The paper fixes the noise interval at [0, 0.3] but does not publish the
     * PRNG seed, trial count, distribution, or resampling schedule. This
     * implementation uses a reproducible iid uniform perturbation matrix for
     * each start-node trial and records those choices in the solver config.
     */
    public List<RobustRow> separateTwoPathCuts(List<Column> columns,
                                               double[] solution) {
        List<RobustRow> newRows = new ArrayList<>();
        if (columns == null || solution == null || solution.length == 0
                || robustRows.size() >= maxRobustRows) return newRows;
        twoPathSeparationRounds++;

        int lastCustomer = instance.getNumNodes() - 1;
        double[][] fractionalArcFlow = fractionalArcFlow(columns, solution);
        Map<String, TwoPathCandidate> candidatesByKey = new LinkedHashMap<>();
        Set<String> checkedThisRound = new HashSet<>();
        TwoPathStatsAccumulator stats = new TwoPathStatsAccumulator();
        for (int startNode = 1; startNode < lastCustomer; startNode++) {
            stats.startNodes++;
            for (int trial = 0; trial < twoPathTrialsPerStart; trial++) {
                stats.trials++;
                BitSet set = new BitSet(instance.getNumNodes());
                set.set(startNode);
                long trialSeed = twoPathTrialSeed(
                        twoPathSeparationRounds, startNode, trial);
                double[][] randomizedArcFlow = randomizedArcFlow(
                        fractionalArcFlow, trialSeed);
                growTwoPathCandidate(set, fractionalArcFlow, randomizedArcFlow,
                        candidatesByKey, checkedThisRound, stats, startNode, trial);
            }
        }

        List<TwoPathCandidate> candidates = new ArrayList<>(candidatesByKey.values());
        candidates.sort(Comparator
                .comparingDouble(TwoPathCandidate::violation).reversed()
                .thenComparing(TwoPathCandidate::key));
        int remaining = maxRobustRows - robustRows.size();
        for (int i = 0; i < candidates.size() && newRows.size() < remaining; i++) {
            TwoPathCandidate candidate = candidates.get(i);
            RobustRow row = RobustRow.certifiedArcAdditive(
                    nextRobustRowId++, "2PATH", RobustRow.Sense.GE,
                    candidate.arcCoefficients(), 2.0);
            if (!robustRows.contains(row)) {
                robustRows.add(row);
                newRows.add(row);
            }
        }

        stats.candidates = candidates.size();
        stats.rowsAdded = newRows.size();
        lastTwoPathSeparationStats = stats.snapshot(
                twoPathRandomSeed, twoPathTrialsPerStart,
                twoPathNoiseMax, twoPathMaxStates);

        if (twoPathSeparationRounds == 1) {
            System.out.printf(Locale.ROOT,
                    "  [RobustCuts] 2-path separation: iidUniformPerTrialArc, "
                            + "seed=%d, trialsPerStart=%d, noiseMax=%.3f, "
                            + "flowStop=%.1f, maxStates=%d%n",
                    twoPathRandomSeed, twoPathTrialsPerStart, twoPathNoiseMax,
                    TWO_PATH_FLOW_STOP, twoPathMaxStates);
        }
        System.out.printf(Locale.ROOT,
                "  [RobustCuts] 2-path stats: trials=%d, growthSteps=%d, "
                        + "exactChecks=%d, cacheHits=%d, incomplete=%d, "
                        + "candidates=%d, traceHash=%016x%n",
                stats.trials, stats.growthSteps, stats.exactChecks,
                stats.cacheHits, stats.incompleteChecks, stats.candidates,
                stats.growthTraceHash);
        if (!newRows.isEmpty()) {
            System.out.printf("  [RobustCuts] Round %d: added %d two-path rows "
                            + "(total %d)%n",
                    twoPathSeparationRounds, newRows.size(), robustRows.size());
        }
        return newRows;
    }

    private void growTwoPathCandidate(BitSet seed,
                                      double[][] fractionalArcFlow,
                                      double[][] randomizedArcFlow,
                                      Map<String, TwoPathCandidate> candidates,
                                      Set<String> checkedThisRound,
                                      TwoPathStatsAccumulator stats,
                                      int startNode,
                                      int trial) {
        BitSet current = (BitSet) seed.clone();
        DirectedCutFlow trueFlow = new DirectedCutFlow(current, fractionalArcFlow);
        DirectedCutFlow randomizedFlow = new DirectedCutFlow(current, randomizedArcFlow);
        int customerCount = instance.getNumNodes() - 2;
        for (int step = 0; step <= customerCount; step++) {
            stats.growthSteps++;
            double flow = trueFlow.currentFlow();
            String key = bitSetKey(current);
            if (flow < 2.0) {
                if (checkedThisRound.add(key)) {
                    TwoPathFeasibility check = twoPathFeasibilityCache.get(key);
                    if (check == null) {
                        stats.exactChecks++;
                        check = checkTwoPathOrderedFeasibility(current);
                        twoPathFeasibilityCache.put(key, check);
                    } else {
                        stats.cacheHits++;
                    }
                    if (!check.complete()) {
                        stats.incompleteChecks++;
                    } else if (check.feasible()) {
                        stats.completeFeasibleChecks++;
                    } else {
                        stats.completeInfeasibleChecks++;
                        if (2.0 - flow > violationThreshold) {
                            candidates.putIfAbsent(key, new TwoPathCandidate(
                                    key, 2.0 - flow, cutSetArcCoefficients(current)));
                        }
                    }
                } else {
                    stats.duplicateSetSkips++;
                }
            }
            if (flow > TWO_PATH_FLOW_STOP) break;

            int bestNode = -1;
            double bestFlow = Double.POSITIVE_INFINITY;
            for (int node = 1; node < instance.getNumNodes() - 1; node++) {
                if (current.get(node)) continue;
                double expandedFlow = randomizedFlow.expandedFlow(node);
                if (expandedFlow < bestFlow - 1e-9
                        || (Math.abs(expandedFlow - bestFlow) <= 1e-9
                            && (bestNode < 0 || node < bestNode))) {
                    bestFlow = expandedFlow;
                    bestNode = node;
                }
            }
            if (bestNode < 0) break;
            stats.trace(startNode, trial, step, bestNode);
            current.set(bestNode);
            trueFlow.addNode(bestNode);
            randomizedFlow.addNode(bestNode);
        }
    }

    private double[][] fractionalArcFlow(List<Column> columns, double[] solution) {
        double[][] flow = new double[instance.getNumNodes()][instance.getNumNodes()];
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            double value = solution[k];
            if (value <= 1e-9) continue;
            int[] route = columns.get(k).getNodeSequence();
            for (int i = 1; i < route.length; i++) {
                flow[route[i - 1]][route[i]] += value;
            }
        }
        return flow;
    }

    private double[][] randomizedArcFlow(double[][] base, long trialSeed) {
        if (twoPathNoiseMax <= 0.0) return base;
        int nodes = instance.getNumNodes();
        double[][] randomized = new double[nodes][nodes];
        SplittableRandom random = new SplittableRandom(trialSeed);
        for (int from = 0; from < nodes; from++) {
            for (int to = 0; to < nodes; to++) {
                randomized[from][to] = base[from][to];
                if (from != to && routeArcAllowed(from, to)
                        && instance.isFeasibleArc(from, to)) {
                    randomized[from][to] += random.nextDouble() * twoPathNoiseMax;
                }
            }
        }
        return randomized;
    }

    private boolean routeArcAllowed(int from, int to) {
        return from != instance.getEndDepotIndex()
                && to != instance.getStartDepotIndex();
    }

    private long twoPathTrialSeed(int round, int startNode, int trial) {
        long value = twoPathRandomSeed;
        value ^= 0x9E3779B97F4A7C15L * round;
        value ^= 0xBF58476D1CE4E5B9L * startNode;
        value ^= 0x94D049BB133111EBL * (trial + 1L);
        return mix64(value);
    }

    private static long mix64(long value) {
        value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
        value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
        return value ^ (value >>> 31);
    }

    /**
     * Determines whether one route can serve the required nodes in the paper's
     * predecessor -> S -> successor order. A non-complete result is not a
     * certificate of infeasibility and is therefore never separated as a cut.
     */
    public TwoPathFeasibility checkTwoPathOrderedFeasibility(BitSet set) {
        Objects.requireNonNull(set, "set");
        List<Integer> predecessors = new ArrayList<>();
        List<Integer> middle = new ArrayList<>();
        List<Integer> successors = new ArrayList<>();
        for (int node = 1; node < instance.getNumNodes() - 1; node++) {
            if (set.get(node)) {
                middle.add(node);
            } else if (instance.isPickup(node)
                    && set.get(instance.getDeliveryIndex(instance.getRequestId(node)))) {
                predecessors.add(node);
            } else if (instance.isDelivery(node)
                    && set.get(instance.getPickupIndex(instance.getRequestId(node)))) {
                successors.add(node);
            }
        }

        List<Integer> required = new ArrayList<>(predecessors.size()
                + middle.size() + successors.size());
        required.addAll(predecessors);
        required.addAll(middle);
        required.addAll(successors);
        if (required.isEmpty()) return new TwoPathFeasibility(true, true, 0);

        int[] nodeByLocal = new int[required.size()];
        int[] localByNode = new int[instance.getNumNodes()];
        Arrays.fill(localByNode, -1);
        for (int i = 0; i < required.size(); i++) {
            nodeByLocal[i] = required.get(i);
            localByNode[required.get(i)] = i;
        }
        BitSet[] groupMasks = {new BitSet(required.size()),
                new BitSet(required.size()), new BitSet(required.size())};
        for (int i = 0; i < predecessors.size(); i++) groupMasks[0].set(i);
        for (int i = 0; i < middle.size(); i++) groupMasks[1].set(predecessors.size() + i);
        for (int i = 0; i < successors.size(); i++) {
            groupMasks[2].set(predecessors.size() + middle.size() + i);
        }

        TwoPathSearchContext context = new TwoPathSearchContext(twoPathMaxStates);
        Map<TwoPathStateKey, Double> bestTimes = new HashMap<>();
        boolean feasible = searchOrderedPath(instance.getStartDepotIndex(),
                instance.getStartDepot().getReadyTime(), 0.0, new BitSet(required.size()),
                nodeByLocal, localByNode, groupMasks, bestTimes, context);
        return new TwoPathFeasibility(feasible, !context.limitExceeded, context.states);
    }

    private boolean searchOrderedPath(int lastNode, double currentTime, double load,
                                      BitSet visited, int[] nodeByLocal,
                                      int[] localByNode, BitSet[] groupMasks,
                                      Map<TwoPathStateKey, Double> bestTimes,
                                      TwoPathSearchContext context) {
        if (context.limitExceeded) return false;
        int stage = 0;
        while (stage < groupMasks.length && containsAll(visited, groupMasks[stage])) stage++;
        String visitedKey = bitSetKey(visited);
        TwoPathStateKey stateKey = new TwoPathStateKey(lastNode, visitedKey);
        Double previous = bestTimes.get(stateKey);
        if (previous != null && currentTime >= previous - 1e-9) return false;
        bestTimes.put(stateKey, currentTime);
        context.states++;
        if (context.maxStates > 0 && context.states > context.maxStates) {
            context.limitExceeded = true;
            return false;
        }

        if (stage == groupMasks.length) {
            int end = instance.getEndDepotIndex();
            double endTime = extendTime(lastNode, end, currentTime);
            if (!Double.isFinite(endTime)) return false;
            double duration = endTime - instance.getStartDepot().getReadyTime();
            return instance.getMaxRouteDuration() <= 0.0
                    || duration <= instance.getMaxRouteDuration() + 1e-7;
        }

        for (int local = groupMasks[stage].nextSetBit(0); local >= 0;
             local = groupMasks[stage].nextSetBit(local + 1)) {
            if (visited.get(local)) continue;
            int node = nodeByLocal[local];
            if (instance.isDelivery(node)) {
                int pickup = instance.getPickupIndex(instance.getRequestId(node));
                int pickupLocal = pickup < localByNode.length ? localByNode[pickup] : -1;
                if (pickupLocal < 0 || !visited.get(pickupLocal)) continue;
            }
            double nextLoad = load + instance.getNode(node).getLoad();
            if (nextLoad < -1e-7 || nextLoad > instance.getVehicleCapacity() + 1e-7) {
                continue;
            }
            double nextTime = extendTime(lastNode, node, currentTime);
            if (!Double.isFinite(nextTime)) continue;
            BitSet nextVisited = (BitSet) visited.clone();
            nextVisited.set(local);
            if (searchOrderedPath(node, nextTime, nextLoad, nextVisited,
                    nodeByLocal, localByNode, groupMasks, bestTimes, context)) {
                return true;
            }
            if (context.limitExceeded) return false;
        }
        return false;
    }

    private double extendTime(int from, int to, double currentTime) {
        if (!instance.isFeasibleArc(from, to)) return Double.POSITIVE_INFINITY;
        double arrival = currentTime + instance.getNode(from).getServiceTime()
                + instance.getTravelTime(from, to);
        double serviceStart = Math.max(arrival, instance.getNode(to).getReadyTime());
        return serviceStart <= instance.getNode(to).getDueTime() + 1e-7
                ? serviceStart : Double.POSITIVE_INFINITY;
    }

    private static boolean containsAll(BitSet value, BitSet required) {
        BitSet missing = (BitSet) required.clone();
        missing.andNot(value);
        return missing.isEmpty();
    }

    private void growRoundedCapacityCandidate(BitSet seed,
                                              List<Column> columns,
                                              double[] solution,
                                              List<RobustCandidate> candidates,
                                              Set<String> seen) {
        BitSet current = (BitSet) seed.clone();
        int customerCount = instance.getNumNodes() - 2;
        for (int step = 0; step < customerCount; step++) {
            addRoundedCapacityCandidate(current, columns, solution, candidates, seen);
            int bestNode = -1;
            double bestFlow = Double.POSITIVE_INFINITY;
            for (int node = 1; node < instance.getNumNodes() - 1; node++) {
                if (current.get(node)) continue;
                BitSet expanded = (BitSet) current.clone();
                expanded.set(node);
                double flow = cutSetFlow(expanded, columns, solution);
                if (flow < bestFlow - 1e-9
                        || (Math.abs(flow - bestFlow) <= 1e-9 && node < bestNode)) {
                    bestFlow = flow;
                    bestNode = node;
                }
            }
            if (bestNode < 0) break;
            current.set(bestNode);
        }
    }

    private void addRoundedCapacityCandidate(BitSet set,
                                             List<Column> columns,
                                             double[] solution,
                                             List<RobustCandidate> candidates,
                                             Set<String> seen) {
        int customerCount = instance.getNumNodes() - 2;
        if (set.isEmpty() || set.cardinality() >= customerCount) return;
        String key = bitSetKey(set);
        if (!seen.add(key)) return;

        int rhs = roundedCapacityRhs(set);
        Map<Long, Double> arcs = cutSetArcCoefficients(set);
        double lhs = 0.0;
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            if (solution[k] <= 1e-9) continue;
            lhs += solution[k] * routeCoefficient(arcs, columns.get(k).getNodeSequence());
        }
        double violation = rhs - lhs;
        if (violation > violationThreshold) {
            candidates.add(new RobustCandidate(key, violation, rhs, arcs));
        }
    }

    private int roundedCapacityRhs(BitSet set) {
        double predecessorLoad = 0.0;
        double successorLoad = 0.0;
        double capacity = instance.getVehicleCapacity();
        for (int r = 0; r < numRequests; r++) {
            int pickup = instance.getPickupIndex(r);
            int delivery = instance.getDeliveryIndex(r);
            if (set.get(delivery) && !set.get(pickup)) {
                predecessorLoad += instance.getNode(pickup).getLoad();
            }
            if (set.get(pickup) && !set.get(delivery)) {
                successorLoad -= instance.getNode(delivery).getLoad();
            }
        }
        int a = capacity > 1e-9
                ? (int) Math.ceil(Math.max(0.0, predecessorLoad) / capacity - 1e-9) : 0;
        int b = capacity > 1e-9
                ? (int) Math.ceil(Math.max(0.0, successorLoad) / capacity - 1e-9) : 0;
        return Math.max(1, Math.max(a, b));
    }

    /** Rounded-capacity lower bound kappa(S), exposed for verification. */
    public int getRoundedCapacityRhs(BitSet set) {
        Objects.requireNonNull(set, "set");
        return roundedCapacityRhs(set);
    }

    private Map<Long, Double> cutSetArcCoefficients(BitSet set) {
        Map<Long, Double> arcs = new LinkedHashMap<>();
        for (int from = 0; from < instance.getNumNodes(); from++) {
            if (!set.get(from)) continue;
            for (int to = 0; to < instance.getNumNodes(); to++) {
                if (set.get(to) || !instance.isFeasibleArc(from, to)) continue;
                arcs.put(RobustRow.arcKey(from, to), 1.0);
            }
        }
        return arcs;
    }

    /** Directed delta+(S) coefficients, exposed as an immutable verification view. */
    public Map<Long, Double> getCutSetArcCoefficients(BitSet set) {
        Objects.requireNonNull(set, "set");
        return Collections.unmodifiableMap(new LinkedHashMap<>(cutSetArcCoefficients(set)));
    }

    private static double routeCoefficient(Map<Long, Double> arcs, int[] route) {
        double value = 0.0;
        for (int i = 1; i < route.length; i++) {
            value += arcs.getOrDefault(RobustRow.arcKey(route[i - 1], route[i]), 0.0);
        }
        return value;
    }

    private double cutSetFlow(BitSet set, List<Column> columns, double[] solution) {
        Map<Long, Double> arcs = cutSetArcCoefficients(set);
        double flow = 0.0;
        for (int k = 0; k < columns.size() && k < solution.length; k++) {
            if (solution[k] <= 1e-9) continue;
            flow += solution[k] * routeCoefficient(arcs, columns.get(k).getNodeSequence());
        }
        return flow;
    }

    private static String bitSetKey(BitSet set) {
        StringBuilder key = new StringBuilder();
        for (int node = set.nextSetBit(0); node >= 0; node = set.nextSetBit(node + 1)) {
            if (key.length() > 0) key.append(',');
            key.append(node);
        }
        return key.toString();
    }

    public void addCut(SubsetRowCut cut) {
        requirePaperSubsetRowCut(cut);
        if (cuts.size() < maxCuts && !cuts.contains(cut)) {
            cuts.add(cut);
        }
    }

    // =====================================================================
    // Separation
    // =====================================================================

    /**
     * Separate violated SR cuts from the current fractional solution.
     * @return the list of newly added cuts
     */
    public List<SubsetRowCut> separateCuts(List<Column> columns, double[] solution) {
        List<SubsetRowCut> newCuts = new ArrayList<>();
        if (solution == null || columns == null) return newCuts;
        separationRounds++;
        if (cuts.size() >= maxCuts || maxSubsetSize < 3) return newCuts;

        // Only consider requests that actually appear in the current columns.
        boolean[] present = new boolean[numRequests];
        for (Column col : columns) {
            for (int r : col.getServedRequestArray()) {
                if (r >= 0 && r < numRequests) present[r] = true;
            }
        }
        List<Integer> avail = new ArrayList<>();
        for (int r = 0; r < numRequests; r++) if (present[r]) avail.add(r);

        Map<Long, Double> pairActivity = new HashMap<>();
        Map<Long, Double> tripleActivity = new HashMap<>();
        int activeColumns = Math.min(columns.size(), solution.length);
        for (int k = 0; k < activeColumns; k++) {
            double theta = solution[k];
            if (theta <= 1e-9) continue;
            int[] served = sortedUniqueRequests(columns.get(k).getServedRequestArray());
            for (int a = 0; a < served.length; a++) {
                for (int b = a + 1; b < served.length; b++) {
                    pairActivity.merge(pairKey(served[a], served[b]), theta, Double::sum);
                    for (int c = b + 1; c < served.length; c++) {
                        tripleActivity.merge(
                                tripleKey(served[a], served[b], served[c]),
                                theta, Double::sum);
                    }
                }
            }
        }

        Set<Long> existingTriples = new HashSet<>();
        for (SubsetRowCut cut : cuts) {
            int[] subset = cut.getSubsetRequests().stream()
                    .mapToInt(Integer::intValue).sorted().toArray();
            existingTriples.add(tripleKey(subset[0], subset[1], subset[2]));
        }

        Comparator<Candidate> ranking = Comparator
                .comparingDouble(Candidate::violation).reversed()
                .thenComparingInt(Candidate::r0)
                .thenComparingInt(Candidate::r1)
                .thenComparingInt(Candidate::r2);
        int remaining = maxCuts - cuts.size();
        PriorityQueue<Candidate> bestCandidates = new PriorityQueue<>(
                Math.max(1, remaining), ranking.reversed());
        for (int a = 0; a < avail.size(); a++) {
            for (int b = a + 1; b < avail.size(); b++) {
                for (int c = b + 1; c < avail.size(); c++) {
                    int r0 = avail.get(a);
                    int r1 = avail.get(b);
                    int r2 = avail.get(c);
                    long key = tripleKey(r0, r1, r2);
                    if (existingTriples.contains(key)) continue;
                    double lhs = pairActivity.getOrDefault(pairKey(r0, r1), 0.0)
                            + pairActivity.getOrDefault(pairKey(r0, r2), 0.0)
                            + pairActivity.getOrDefault(pairKey(r1, r2), 0.0)
                            - 2.0 * tripleActivity.getOrDefault(key, 0.0);
                    double violation = lhs - 1.0;
                    if (violation <= violationThreshold) continue;
                    Candidate candidate = new Candidate(r0, r1, r2, violation);
                    if (bestCandidates.size() < remaining) {
                        bestCandidates.add(candidate);
                    } else if (ranking.compare(candidate, bestCandidates.peek()) < 0) {
                        bestCandidates.poll();
                        bestCandidates.add(candidate);
                    }
                }
            }
        }

        List<Candidate> candidates = new ArrayList<>(bestCandidates);
        candidates.sort(ranking);
        for (int i = 0; i < candidates.size() && i < remaining; i++) {
            Candidate candidate = candidates.get(i);
            SubsetRowCut cut = new SubsetRowCut(nextCutId++, candidate.subset(), 2);
            cuts.add(cut);
            newCuts.add(cut);
        }

        if (!newCuts.isEmpty()) {
            System.out.printf("  [Cuts] Round %d: added %d SR cuts (total %d)%n",
                    separationRounds, newCuts.size(), cuts.size());
        }
        return newCuts;
    }

    private int[] sortedUniqueRequests(int[] requests) {
        int[] sorted = requests.clone();
        Arrays.sort(sorted);
        int size = 0;
        for (int request : sorted) {
            if (request < 0 || request >= numRequests) continue;
            if (size == 0 || sorted[size - 1] != request) {
                sorted[size++] = request;
            }
        }
        return Arrays.copyOf(sorted, size);
    }

    private long pairKey(int r0, int r1) {
        return (long) r0 * numRequests + r1;
    }

    private long tripleKey(int r0, int r1, int r2) {
        return ((long) r0 * numRequests + r1) * numRequests + r2;
    }

    private static void requirePaperSubsetRowCut(SubsetRowCut cut) {
        Objects.requireNonNull(cut, "cut");
        if (cut.getL() != 2 || cut.getSubsetRequests().size() != 3) {
            throw new IllegalArgumentException(
                    "Paper SR mode requires l=2 and exactly three requests");
        }
    }

    private record Candidate(int r0, int r1, int r2, double violation) {
        Set<Integer> subset() {
            return Set.of(r0, r1, r2);
        }
    }

    // =====================================================================
    // Pricing / master support
    // =====================================================================

    /** Total reduced-cost contribution of all active cuts for a served-request set. */
    public double getCutContribution(Set<Integer> servedRequests) {
        double contribution = 0.0;
        for (SubsetRowCut cut : cuts) {
            contribution += cut.getReducedCostContribution(servedRequests);
        }
        return contribution;
    }

    /** Total reduced-cost contribution of all active cuts for a node sequence. */
    public double getCutContribution(int[] nodeSequence) {
        Set<Integer> served = servedRequestsOf(nodeSequence);
        return getCutContribution(served);
    }

    /** Total reduced-cost contribution of robust rows on a complete route. */
    public double getRobustContribution(int[] nodeSequence) {
        double contribution = 0.0;
        for (RobustRow row : robustRows) {
            contribution += row.getReducedCostContribution(nodeSequence);
        }
        return contribution;
    }

    private Set<Integer> servedRequestsOf(int[] nodeSequence) {
        Set<Integer> served = new HashSet<>();
        Set<Integer> pickups = new HashSet<>();
        Set<Integer> deliveries = new HashSet<>();
        for (int node : nodeSequence) {
            if (node <= 0 || node >= instance.getNumNodes() - 1) continue;
            int reqId = instance.getRequestId(node);
            if (reqId < 0 || reqId >= numRequests) continue;
            if (instance.isPickup(node)) pickups.add(reqId);
            else if (instance.isDelivery(node)) deliveries.add(reqId);
        }
        served.addAll(pickups);
        served.retainAll(deliveries);
        return served;
    }

    /** Check whether a route satisfies every active SR cut (always true for elementary routes). */
    public boolean checkFeasibility(int[] nodeSequence) {
        Set<Integer> served = servedRequestsOf(nodeSequence);
        for (SubsetRowCut cut : cuts) {
            if (cut.getCoefficient(served) > cut.getRhs() + 1e-6) return false;
        }
        return true;
    }

    public int getNumCuts() { return cuts.size(); }
    public int getNumRobustRows() { return robustRows.size(); }
    public int getMaxRobustRows() { return maxRobustRows; }
    public int getMaxCuts() { return maxCuts; }
    public int getSeparationRounds() { return separationRounds; }
    public int getRobustSeparationRounds() { return robustSeparationRounds; }
    public int getTwoPathSeparationRounds() { return twoPathSeparationRounds; }
    public TwoPathSeparationStats getLastTwoPathSeparationStats() {
        return lastTwoPathSeparationStats;
    }
    public int getTwoPathFeasibilityCacheSize() {
        return twoPathFeasibilityCache.size();
    }

    private record RobustCandidate(String key, double violation, int rhs,
                                   Map<Long, Double> arcCoefficients) {}

    private record TwoPathCandidate(String key, double violation,
                                    Map<Long, Double> arcCoefficients) {}

    public record TwoPathFeasibility(boolean feasible, boolean complete, int states) {}

    public record TwoPathSeparationStats(
            long randomSeed,
            int trialsPerStart,
            double noiseMax,
            int maxStates,
            int startNodes,
            int trials,
            int growthSteps,
            int exactChecks,
            int cacheHits,
            int duplicateSetSkips,
            int completeFeasibleChecks,
            int completeInfeasibleChecks,
            int incompleteChecks,
            int candidates,
            int rowsAdded,
            long growthTraceHash) {

        private static TwoPathSeparationStats empty(
                long randomSeed, int trialsPerStart,
                double noiseMax, int maxStates) {
            return new TwoPathSeparationStats(randomSeed, trialsPerStart,
                    noiseMax, maxStates, 0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0L);
        }
    }

    private record TwoPathStateKey(int lastNode, String visitedKey) {}

    private static final class TwoPathStatsAccumulator {
        int startNodes;
        int trials;
        int growthSteps;
        int exactChecks;
        int cacheHits;
        int duplicateSetSkips;
        int completeFeasibleChecks;
        int completeInfeasibleChecks;
        int incompleteChecks;
        int candidates;
        int rowsAdded;
        long growthTraceHash = 0xCBF29CE484222325L;

        void trace(int startNode, int trial, int step, int chosenNode) {
            growthTraceHash ^= startNode;
            growthTraceHash *= 0x100000001B3L;
            growthTraceHash ^= trial;
            growthTraceHash *= 0x100000001B3L;
            growthTraceHash ^= step;
            growthTraceHash *= 0x100000001B3L;
            growthTraceHash ^= chosenNode;
            growthTraceHash *= 0x100000001B3L;
        }

        TwoPathSeparationStats snapshot(
                long randomSeed, int trialsPerStart,
                double noiseMax, int maxStates) {
            return new TwoPathSeparationStats(randomSeed, trialsPerStart,
                    noiseMax, maxStates, startNodes, trials, growthSteps,
                    exactChecks, cacheHits, duplicateSetSkips,
                    completeFeasibleChecks, completeInfeasibleChecks,
                    incompleteChecks, candidates, rowsAdded, growthTraceHash);
        }
    }

    private static final class DirectedCutFlow {
        private final double[][] weights;
        private final boolean[] inSet;
        private final double[] inboundFromSet;
        private final double[] outboundToOutside;
        private double currentFlow;

        DirectedCutFlow(BitSet initialSet, double[][] weights) {
            this.weights = weights;
            this.inSet = new boolean[weights.length];
            this.inboundFromSet = new double[weights.length];
            this.outboundToOutside = new double[weights.length];
            for (int node = initialSet.nextSetBit(0); node >= 0;
                 node = initialSet.nextSetBit(node + 1)) {
                inSet[node] = true;
            }
            for (int from = 0; from < weights.length; from++) {
                for (int to = 0; to < weights.length; to++) {
                    double value = weights[from][to];
                    if (inSet[from]) inboundFromSet[to] += value;
                    if (!inSet[to] && from != to) outboundToOutside[from] += value;
                    if (inSet[from] && !inSet[to]) currentFlow += value;
                }
            }
        }

        double currentFlow() {
            return currentFlow;
        }

        double expandedFlow(int node) {
            return currentFlow - inboundFromSet[node] + outboundToOutside[node];
        }

        void addNode(int node) {
            if (inSet[node]) return;
            double expanded = expandedFlow(node);
            for (int other = 0; other < weights.length; other++) {
                if (inSet[other] || other == node) continue;
                inboundFromSet[other] += weights[node][other];
                outboundToOutside[other] -= weights[other][node];
            }
            inSet[node] = true;
            currentFlow = expanded;
        }
    }

    private static final class TwoPathSearchContext {
        final int maxStates;
        int states;
        boolean limitExceeded;

        TwoPathSearchContext(int maxStates) {
            this.maxStates = maxStates;
        }
    }

    private static long longProperty(String key, long defaultValue) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) return defaultValue;
        return Long.parseLong(value.trim());
    }

    private static int positiveIntProperty(String key, int defaultValue) {
        int value = nonNegativeIntProperty(key, defaultValue);
        if (value <= 0) {
            throw new IllegalArgumentException(key + " must be positive");
        }
        return value;
    }

    private static int nonNegativeIntProperty(String key, int defaultValue) {
        String raw = System.getProperty(key);
        if (raw == null || raw.isBlank()) return defaultValue;
        int value = Integer.parseInt(raw.trim());
        if (value < 0) {
            throw new IllegalArgumentException(key + " must be non-negative");
        }
        return value;
    }

    private static double nonNegativeDoubleProperty(String key, double defaultValue) {
        String raw = System.getProperty(key);
        if (raw == null || raw.isBlank()) return defaultValue;
        double value = Double.parseDouble(raw.trim());
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException(key + " must be finite and non-negative");
        }
        return value;
    }

    /**
     * Robust master row. Coefficients are stored per directed arc and
     * accumulated along a complete route; they must not be reduced to a served
     * request set. Its signed dual contributes -omega * coefficient(route) to
     * pricing, as in Ropke et al. (2009).
     */
    public static final class RobustRow {
        public enum Sense { GE, LE }

        /**
         * Declares whether this master row has an exact pricing-dual
         * representation.  Family names are deliberately not used as a
         * capability whitelist: any directed-arc additive row can be
         * certified, while a future row without that structure must opt out.
         */
        public enum PricingDualCapability {
            DIRECTED_ARC_ADDITIVE,
            NOT_CERTIFIED
        }

        /** Independent evidence that the inequality is valid for the original PDPTW. */
        public enum ValidityCertification {
            VALID_INEQUALITY_CERTIFIED,
            NOT_CERTIFIED
        }

        private final int rowId;
        private final String family;
        private final Sense sense;
        private final Map<Long, Double> arcCoefficients;
        private final double rhs;
        private PricingDualCapability pricingDualCapability;
        private ValidityCertification validityCertification;
        private double omega;

        public RobustRow(int rowId, Map<Long, Double> arcCoefficients, double rhs) {
            this(rowId, "ROBUST", Sense.GE, arcCoefficients, rhs,
                    PricingDualCapability.DIRECTED_ARC_ADDITIVE,
                    ValidityCertification.NOT_CERTIFIED);
        }

        public RobustRow(int rowId, String family,
                         Map<Long, Double> arcCoefficients, double rhs) {
            this(rowId, family, Sense.GE, arcCoefficients, rhs,
                    PricingDualCapability.DIRECTED_ARC_ADDITIVE,
                    ValidityCertification.NOT_CERTIFIED);
        }

        public RobustRow(int rowId, String family, Sense sense,
                         Map<Long, Double> arcCoefficients, double rhs) {
            this(rowId, family, sense, arcCoefficients, rhs,
                    PricingDualCapability.DIRECTED_ARC_ADDITIVE,
                    ValidityCertification.NOT_CERTIFIED);
        }

        public RobustRow(int rowId, String family, Sense sense,
                         Map<Long, Double> arcCoefficients, double rhs,
                         PricingDualCapability pricingDualCapability) {
            this(rowId, family, sense, arcCoefficients, rhs,
                    pricingDualCapability, ValidityCertification.NOT_CERTIFIED);
        }

        public RobustRow(int rowId, String family, Sense sense,
                         Map<Long, Double> arcCoefficients, double rhs,
                         PricingDualCapability pricingDualCapability,
                         ValidityCertification validityCertification) {
            if (arcCoefficients == null) throw new IllegalArgumentException("arcCoefficients");
            if (!Double.isFinite(rhs)) throw new IllegalArgumentException("rhs must be finite");
            this.rowId = rowId;
            this.family = family == null ? "ROBUST" : family;
            this.sense = Objects.requireNonNull(sense, "sense");
            this.pricingDualCapability = Objects.requireNonNull(
                    pricingDualCapability, "pricingDualCapability");
            this.validityCertification = Objects.requireNonNull(
                    validityCertification, "validityCertification");
            Map<Long, Double> copy = new LinkedHashMap<>();
            for (Map.Entry<Long, Double> entry : arcCoefficients.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null
                        || !Double.isFinite(entry.getValue())) {
                    throw new IllegalArgumentException("arc coefficient must be finite");
                }
                if (Math.abs(entry.getValue()) > 1e-12) {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
            this.arcCoefficients = Collections.unmodifiableMap(copy);
            this.rhs = rhs;
            this.omega = 0.0;
        }

        public static RobustRow certifiedArcAdditive(
                int rowId, String family, Sense sense,
                Map<Long, Double> arcCoefficients, double rhs) {
            return new RobustRow(rowId, family, sense, arcCoefficients, rhs,
                    PricingDualCapability.DIRECTED_ARC_ADDITIVE,
                    ValidityCertification.VALID_INEQUALITY_CERTIFIED);
        }

        public static long arcKey(int from, int to) {
            return ((long) from << 32) ^ (to & 0xffffffffL);
        }

        public int getRowId() { return rowId; }
        public String getFamily() { return family; }
        public Sense getSense() { return sense; }
        public Map<Long, Double> getArcCoefficients() { return arcCoefficients; }
        public double getRhs() { return rhs; }
        public double getOmega() { return omega; }
        public PricingDualCapability getPricingDualCapability() {
            return pricingDualCapability;
        }
        public boolean supportsPricingDual() {
            return pricingDualCapability == PricingDualCapability.DIRECTED_ARC_ADDITIVE;
        }
        public ValidityCertification getValidityCertification() {
            return validityCertification;
        }
        public boolean isValidityCertified() {
            return validityCertification
                    == ValidityCertification.VALID_INEQUALITY_CERTIFIED;
        }
        public boolean supportsExactPricingCertificate() {
            return supportsPricingDual() && isValidityCertified();
        }

        /**
         * Keep one mathematical master row while retaining the least trusted
         * certificate among equivalent sources. This prevents insertion order
         * from upgrading an exact lower-bound claim.
         */
        public void mergeCertificationConservatively(RobustRow equivalent) {
            Objects.requireNonNull(equivalent, "equivalent");
            if (!equals(equivalent)) {
                throw new IllegalArgumentException("rows are not mathematically equivalent");
            }
            if (!equivalent.supportsPricingDual()) {
                pricingDualCapability = PricingDualCapability.NOT_CERTIFIED;
            }
            if (!equivalent.isValidityCertified()) {
                validityCertification = ValidityCertification.NOT_CERTIFIED;
            }
        }

        public void setOmega(double omega) {
            if (!Double.isFinite(omega)) throw new IllegalArgumentException("omega must be finite");
            this.omega = omega;
        }

        public double getArcCoefficient(int from, int to) {
            return arcCoefficients.getOrDefault(arcKey(from, to), 0.0);
        }

        public double getRouteCoefficient(int[] nodeSequence) {
            if (nodeSequence == null) return 0.0;
            double value = 0.0;
            for (int i = 1; i < nodeSequence.length; i++) {
                value += getArcCoefficient(nodeSequence[i - 1], nodeSequence[i]);
            }
            return value;
        }

        public double getReducedCostContribution(int[] nodeSequence) {
            return -omega * getRouteCoefficient(nodeSequence);
        }

        public double getReducedCostContribution(int from, int to) {
            return -omega * getArcCoefficient(from, to);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof RobustRow row)) return false;
            return Double.compare(rhs, row.rhs) == 0 && sense == row.sense
                    && Objects.equals(arcCoefficients, row.arcCoefficients);
        }

        @Override
        public int hashCode() {
            return Objects.hash(sense, arcCoefficients, rhs);
        }

        @Override
        public String toString() {
            return String.format("RobustRow[%d] family=%s sense=%s arcs=%d rhs=%.4f "
                            + "omega=%.4f pricingDual=%s validity=%s",
                    rowId, family, sense, arcCoefficients.size(), rhs, omega,
                    pricingDualCapability, validityCertification);
        }
    }
}
