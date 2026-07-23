package pdp.colgen;

import pdp.data.*;
import pdp.cuts.*;
import pdp.branching.BranchingRule;

import java.util.*;

/**
 * Restricted Master Problem (RMP) for PDPTW column generation.
 *
 * Constraint structure (matching Gschwind et al. 2018 / the reference impl):
 *   (1) \sum a_{rk} \theta_k  >=  1   \forall r \in R           (set covering)
 *   (2) \sum \theta_k          <=  K                            (vehicle limit)
 *   (3) \sum gamma_{qk} \theta_k {>=,<=} beta_q             (robust arc rows)
 *   (4) \sum c_{sk} \theta_k   <=  floor(|S|/l)   \forall s \in S (Subset-Row cuts)
 *   (5) branching constraints (vehicle count / arc / precedence)
 *   (6) \theta_k >= 0
 *
 * Duals: pi_r (request, >=0), mu (fleet, <=0), signed omega_q (robust row)
 * and sigma_s (SR cut, <=0) are exposed for the pricing subproblem.
 */
public class MasterProblem {

    private static final double ROBUST_ARTIFICIAL_PENALTY = 1.0e7;
    private static final double ARTIFICIAL_TOL = 1e-7;

    private final PDPTWInstance instance;
    private final int numRequests;
    private final int numBaseConstraints; // numRequests + 1 (vehicle limit)

    // Column pool
    private final List<Column> columns;
    private final List<double[]> coefficients;
    private final List<Double> objectiveCoeffs;

    // Current primal and dual solution
    private double[] solution;
    private double[] robustArtificialValues;
    private double[] dualPrices;
    private double objectiveValue;
    private boolean solved;
    private boolean lastSolveFeasible;
    private long modelVersion;
    private long solvedVersion;

    // Robust arc rows and SR cuts. Robust rows precede SR rows in the RMP.
    private final List<CutManager.RobustRow> activeRobustRows;
    private final List<SubsetRowCut> activeCuts;
    private int numCutConstraints;

    // Branching constraints
    private List<BranchingRule> branchingRules;
    private final List<BranchConstraint> branchConstraints;

    // Constraint type for each row
    private enum ConType {EQ, LE, GE}

    private ConType[] constraintTypes;
    private double[] constraintRHS;

    public MasterProblem(PDPTWInstance instance) {
        this.instance = instance;
        this.numRequests = instance.getNumRequests();
        this.numBaseConstraints = numRequests + 1;
        this.columns = new ArrayList<>();
        this.coefficients = new ArrayList<>();
        this.objectiveCoeffs = new ArrayList<>();
        this.activeRobustRows = new ArrayList<>();
        this.activeCuts = new ArrayList<>();
        this.branchingRules = new ArrayList<>();
        this.branchConstraints = new ArrayList<>();
        this.lastSolveFeasible = false;
        this.robustArtificialValues = new double[0];
        this.objectiveValue = Double.NaN;
        this.modelVersion = 0L;
        this.solvedVersion = -1L;
    }

    // ========================================================================
    // Column management
    // ========================================================================

    public void addColumn(Column column) {
        columns.add(column);
        objectiveCoeffs.add(column.getCost());
        coefficients.add(buildCoefficients(column));
        markModelChanged();
    }

    private double[] buildCoefficients(Column column) {
        int totalCons = getNumConstraints();
        double[] coeff = new double[totalCons];

        // (1) Set covering constraints
        for (int r : column.getServedRequestArray()) {
            if (r >= 0 && r < numRequests) coeff[r] = 1.0;
        }
        // (2) Vehicle limit (artificial columns do not consume a vehicle)
        coeff[numRequests] = column.getFleetCoefficient();
        // (3) Robust rows. Artificial feasibility columns are not vehicle routes.
        for (int q = 0; q < activeRobustRows.size(); q++) {
            coeff[numBaseConstraints + q] = column.isArtificial() ? 0.0
                    : activeRobustRows.get(q).getRouteCoefficient(column.getNodeSequence());
        }
        // (4) SR cut constraints
        for (int s = 0; s < activeCuts.size(); s++) {
            coeff[numBaseConstraints + activeRobustRows.size() + s] =
                    activeCuts.get(s).getCoefficient(column.getServedRequests());
        }
        // (5) Branching constraints
        for (int b = 0; b < branchConstraints.size(); b++) {
            coeff[numBaseConstraints + activeRobustRows.size() + activeCuts.size() + b] =
                    branchConstraints.get(b).getCoefficient(column);
        }
        return coeff;
    }

    // ========================================================================
    // Robust row and SR cut management
    // ========================================================================

    public boolean addRobustRow(CutManager.RobustRow row) {
        Objects.requireNonNull(row, "row");
        if (activeRobustRows.contains(row)) return false;
        activeRobustRows.add(row);
        rebuildCoefficients();
        markModelChanged();
        return true;
    }

    public int addRobustRows(Collection<CutManager.RobustRow> rows) {
        if (rows == null) return 0;
        int added = 0;
        for (CutManager.RobustRow row : rows) {
            Objects.requireNonNull(row, "row");
            if (!activeRobustRows.contains(row)) {
                activeRobustRows.add(row);
                added++;
            }
        }
        if (added > 0) {
            rebuildCoefficients();
            markModelChanged();
        }
        return added;
    }

    public List<CutManager.RobustRow> getActiveRobustRows() {
        return Collections.unmodifiableList(activeRobustRows);
    }

    public boolean addCut(SubsetRowCut cut) {
        if (!activeCuts.contains(cut)) {
            activeCuts.add(cut);
            numCutConstraints = activeCuts.size();
            rebuildCoefficients();
            markModelChanged();
            return true;
        }
        return false;
    }

    public int addCuts(List<SubsetRowCut> cuts) {
        int added = 0;
        for (SubsetRowCut cut : cuts) {
            if (!activeCuts.contains(cut)) {
                activeCuts.add(cut);
                added++;
            }
        }
        if (added > 0) {
            numCutConstraints = activeCuts.size();
            rebuildCoefficients();
            markModelChanged();
        }
        return added;
    }

    public List<SubsetRowCut> getActiveCuts() {
        return Collections.unmodifiableList(activeCuts);
    }

    // ========================================================================
    // Branching management
    // ========================================================================

    public void setBranchingRules(List<BranchingRule> rules) {
        List<BranchingRule> newRules = rules != null ? new ArrayList<>(rules) : new ArrayList<>();
        if (sameBranchingRules(this.branchingRules, newRules)) return;
        this.branchingRules = newRules;
        this.branchConstraints.clear();
        for (BranchingRule rule : this.branchingRules) {
            branchConstraints.add(new BranchConstraint(rule, instance));
        }
        rebuildCoefficients();
        markModelChanged();
    }

    public List<BranchingRule> getBranchingRules() {
        return branchingRules;
    }

    // ========================================================================
    // LP solve
    // ========================================================================

    public double solve() {
        clearSolutionState();
        if (columns.isEmpty()) return Double.NaN;

        solveLp();

        return solved ? objectiveValue : Double.NaN;
    }

    private void solveLp() {
        int numRouteCols = columns.size();
        int numRobustArtificials = activeRobustRows.size();
        int numCols = numRouteCols + numRobustArtificials;
        int numCons = getNumConstraints();

        buildConstraintMeta();

        double[] obj = new double[numCols];
        for (int k = 0; k < numRouteCols; k++) obj[k] = objectiveCoeffs.get(k);
        Arrays.fill(obj, numRouteCols, numCols, ROBUST_ARTIFICIAL_PENALTY);

        List<double[]> lpCoefficients = new ArrayList<>(numCols);
        lpCoefficients.addAll(coefficients);
        for (int q = 0; q < numRobustArtificials; q++) {
            double[] artificial = new double[numCons];
            int row = numBaseConstraints + q;
            artificial[row] = activeRobustRows.get(q).getSense()
                    == CutManager.RobustRow.Sense.GE ? 1.0 : -1.0;
            lpCoefficients.add(artificial);
        }

        LPSolver.ConSense[] senses = new LPSolver.ConSense[numCons];
        double[] rhs = new double[numCons];
        for (int c = 0; c < numCons; c++) {
            switch (constraintTypes[c]) {
                case EQ: senses[c] = LPSolver.ConSense.EQ; break;
                case LE: senses[c] = LPSolver.ConSense.LE; break;
                case GE: senses[c] = LPSolver.ConSense.GE; break;
            }
            rhs[c] = constraintRHS[c];
        }

        LPSolver.Result result = LpSolverBackend.solve(
                numCols, numCons, obj, senses, rhs, lpCoefficients);
        if (result.feasible && result.optimal) {
            this.solution = Arrays.copyOf(result.primal, numRouteCols);
            this.robustArtificialValues = Arrays.copyOfRange(
                    result.primal, numRouteCols, numCols);
            this.dualPrices = result.duals;
            this.objectiveValue = result.objectiveValue;
            solved = true;
            lastSolveFeasible = true;
            solvedVersion = modelVersion;

            // Propagate robust and SR duals onto the row objects for pricing.
            for (int q = 0; q < activeRobustRows.size(); q++) {
                activeRobustRows.get(q).setOmega(dualPrices[numBaseConstraints + q]);
            }
            for (int s = 0; s < activeCuts.size(); s++) {
                activeCuts.get(s).setSigma(
                        dualPrices[numBaseConstraints + activeRobustRows.size() + s]);
            }
        }
    }

    private void buildConstraintMeta() {
        int numCons = getNumConstraints();
        constraintTypes = new ConType[numCons];
        constraintRHS = new double[numCons];

        // (1) Set covering constraints: \sum a_{rk} theta_k >= 1
        for (int r = 0; r < numRequests; r++) {
            constraintTypes[r] = ConType.GE;
            constraintRHS[r] = 1.0;
        }

        // (2) Vehicle limit: \sum theta_k <= numVehicles
        constraintTypes[numRequests] = ConType.LE;
        constraintRHS[numRequests] = instance.getNumVehicles();

        // (3) Robust rows: \sum gamma_{qk} theta_k {>=,<=} beta_q
        for (int q = 0; q < activeRobustRows.size(); q++) {
            int idx = numBaseConstraints + q;
            constraintTypes[idx] = activeRobustRows.get(q).getSense()
                    == CutManager.RobustRow.Sense.GE ? ConType.GE : ConType.LE;
            constraintRHS[idx] = activeRobustRows.get(q).getRhs();
        }

        // (4) SR cut constraints: \sum c_{sk} theta_k <= floor(|S|/l)
        for (int s = 0; s < activeCuts.size(); s++) {
            int idx = numBaseConstraints + activeRobustRows.size() + s;
            constraintTypes[idx] = ConType.LE;
            constraintRHS[idx] = activeCuts.get(s).getRhs();
        }

        // (5) Branching constraints
        for (int b = 0; b < branchConstraints.size(); b++) {
            int idx = numBaseConstraints + activeRobustRows.size() + activeCuts.size() + b;
            BranchConstraint bc = branchConstraints.get(b);
            constraintRHS[idx] = bc.getRHS();
            switch (bc.getType()) {
                case VEHICLE_COUNT:
                    constraintTypes[idx] = bc.getRule().isLeftBranch() ? ConType.LE : ConType.GE;
                    break;
                case SET_OUTFLOW:
                    constraintTypes[idx] = bc.getRule().isLeftBranch() ? ConType.LE : ConType.GE;
                    break;
                case ARC_FORBID:
                    constraintTypes[idx] = ConType.EQ;
                    constraintRHS[idx] = 0.0;
                    break;
                case ARC_FORCE:
                    constraintTypes[idx] = ConType.GE;
                    constraintRHS[idx] = 1.0;
                    break;
                case PRECEDENCE:
                    constraintTypes[idx] = ConType.GE;
                    constraintRHS[idx] = 1.0;
                    break;
                default:
                    constraintTypes[idx] = ConType.EQ;
                    constraintRHS[idx] = 1.0;
                    break;
            }
        }
    }

    // ========================================================================
    // Dual query methods for pricing
    // ========================================================================

    public double[] getDualPrices() {
        requireCurrentSolution();
        return dualPrices.clone();
    }

    public double getObjectiveValue() {
        requireCurrentSolution();
        return objectiveValue;
    }

    /** Request duals pi_r (length = numRequests), indexed by request id. */
    public double[] getRequestDuals() {
        requireCurrentSolution();
        double[] rd = new double[numRequests];
        int n = Math.min(numRequests, dualPrices.length);
        System.arraycopy(dualPrices, 0, rd, 0, n);
        return rd;
    }

    /** Fleet dual mu (dual of the vehicle-limit constraint). */
    public double getFleetDual() {
        requireCurrentSolution();
        return dualPrices.length > numRequests ? dualPrices[numRequests] : 0.0;
    }

    /** Cut duals sigma_s (length = number of active cuts). */
    public double[] getCutDuals() {
        requireCurrentSolution();
        double[] cd = new double[activeCuts.size()];
        for (int s = 0; s < activeCuts.size(); s++) {
            cd[s] = dualPrices[numBaseConstraints + activeRobustRows.size() + s];
        }
        return cd;
    }

    /** Robust-row duals omega_q, ordered before SR cut duals. */
    public double[] getRobustDuals() {
        requireCurrentSolution();
        double[] rd = new double[activeRobustRows.size()];
        for (int q = 0; q < activeRobustRows.size(); q++) {
            rd[q] = dualPrices[numBaseConstraints + q];
        }
        return rd;
    }

    /** Branch-row duals, ordered exactly like getBranchingRules(). */
    public double[] getBranchDuals() {
        requireCurrentSolution();
        double[] bd = new double[branchConstraints.size()];
        int offset = numBaseConstraints + activeRobustRows.size() + activeCuts.size();
        for (int b = 0; b < branchConstraints.size(); b++) {
            bd[b] = dualPrices[offset + b];
        }
        return bd;
    }

    public double[] getSolution() {
        requireCurrentSolution();
        return solution.clone();
    }

    public double[] getRobustArtificialValues() {
        requireCurrentSolution();
        return robustArtificialValues.clone();
    }

    public int getPositiveRobustArtificialCount() {
        requireCurrentSolution();
        int count = 0;
        for (double value : robustArtificialValues) {
            if (value > ARTIFICIAL_TOL) count++;
        }
        return count;
    }

    public double getPositiveRobustArtificialMass() {
        requireCurrentSolution();
        double mass = 0.0;
        for (double value : robustArtificialValues) {
            if (value > ARTIFICIAL_TOL) mass += value;
        }
        return mass;
    }

    public List<Column> getColumns() {
        return Collections.unmodifiableList(columns);
    }

    public int getNumConstraints() {
        return numBaseConstraints + activeRobustRows.size()
                + activeCuts.size() + branchConstraints.size();
    }

    public int getColumnCount() {
        return columns.size();
    }

    public boolean wasLastSolveFeasible() {
        return lastSolveFeasible;
    }

    public long getModelVersion() { return modelVersion; }
    public long getSolvedVersion() { return solvedVersion; }

    public boolean isSolutionCurrent() {
        return solved && solvedVersion == modelVersion;
    }

    public void dispose() {
        // No native resources to release in the fallback-only build.
    }

    // ========================================================================
    // Internal helpers
    // ========================================================================

    private void rebuildCoefficients() {
        coefficients.clear();
        for (Column col : columns) {
            coefficients.add(buildCoefficients(col));
        }
    }

    private void markModelChanged() {
        modelVersion++;
        solution = null;
        robustArtificialValues = new double[0];
        dualPrices = null;
        objectiveValue = Double.NaN;
        solved = false;
        lastSolveFeasible = false;
        // Keep solvedVersion as the version of the last successful solve.  It is
        // now strictly older than modelVersion and therefore cannot be queried.
    }

    private void clearSolutionState() {
        solution = null;
        robustArtificialValues = new double[0];
        dualPrices = null;
        objectiveValue = Double.NaN;
        solved = false;
        lastSolveFeasible = false;
    }

    private void requireCurrentSolution() {
        if (!isSolutionCurrent()) {
            throw new IllegalStateException(String.format(
                    "RMP solution is stale or unavailable (modelVersion=%d, solvedVersion=%d)",
                    modelVersion, solvedVersion));
        }
    }

    private static boolean sameBranchingRules(List<BranchingRule> left,
                                              List<BranchingRule> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            BranchingRule a = left.get(i);
            BranchingRule b = right.get(i);
            if (a.getType() != b.getType()
                    || a.isLeftBranch() != b.isLeftBranch()
                    || Double.compare(a.getRowRhs(), b.getRowRhs()) != 0
                    || a.getNodeA() != b.getNodeA()
                    || a.getNodeB() != b.getNodeB()
                    || a.getRequestA() != b.getRequestA()
                    || a.getRequestB() != b.getRequestB()
                    || !Objects.equals(a.getVertexSet(), b.getVertexSet())) {
                return false;
            }
        }
        return true;
    }

    // ========================================================================
    // Branching constraint wrapper
    // ========================================================================

    private static class BranchConstraint {
        final BranchingRule rule;
        final BranchingRule.BranchType type;

        private final PDPTWInstance instance;

        BranchConstraint(BranchingRule rule, PDPTWInstance instance) {
            this.rule = rule;
            this.type = rule.getType();
            this.instance = instance;
        }

        BranchingRule getRule() {
            return rule;
        }

        BranchingRule.BranchType getType() {
            return type;
        }

        double getCoefficient(Column column) {
            switch (type) {
                case VEHICLE_COUNT:
                    return column.getFleetCoefficient();
                case SET_OUTFLOW:
                    return column.isArtificial() ? 0.0
                            : rule.getRouteCoefficient(column.getNodeSequence(), instance);
                case ARC_FORBID:
                case ARC_FORCE:
                    int[] seq = column.getNodeSequence();
                    for (int i = 1; i < seq.length; i++) {
                        if (seq[i - 1] == rule.getNodeA() && seq[i] == rule.getNodeB()) {
                            return 1.0;
                        }
                    }
                    return 0.0;
                case PRECEDENCE:
                    return rule.isSatisfiedBy(column.getNodeSequence()) ? 1.0 : 0.0;
                default:
                    return 0.0;
            }
        }

        double getRHS() {
            switch (type) {
                case VEHICLE_COUNT:
                    return rule.getRowRhs();
                case SET_OUTFLOW:
                    return rule.getRowRhs();
                case ARC_FORBID:
                    return 0.0;
                case ARC_FORCE:
                    return 1.0;
                default:
                    return 1.0;
            }
        }
    }
}
