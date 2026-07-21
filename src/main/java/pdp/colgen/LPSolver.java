package pdp.colgen;

import java.util.*;

/**
 * A correct, self-contained LP solver used as a fallback when IBM ILOG CPLEX
 * is not available on the system.
 *
 * Solves linear programs of the form
 *     min  c^T x
 *     s.t.  A x  {=,<=,>=}  b
 *            x >= 0
 *
 * using a two-phase tableau simplex method with Bland's rule (guarantees
 * termination, no cycling).  After an optimal solve the dual variables for each
 * constraint are recovered from the optimal basis: in the canonical tableau
 * the basis is the identity, so the dual of constraint i equals the
 * phase-2 objective coefficient of its basic column, i.e. y_i = c[basis[i]].
 */
public class LPSolver {

    public enum ConSense { EQ, LE, GE }

    public static class Result {
        public final double objectiveValue;
        public final double[] primal;     // length = number of structural variables
        public final double[] duals;      // length = number of constraints
        public final boolean feasible;
        public final boolean optimal;

        public Result(double obj, double[] primal, double[] duals, boolean feasible, boolean optimal) {
            this.objectiveValue = obj;
            this.primal = primal;
            this.duals = duals;
            this.feasible = feasible;
            this.optimal = optimal;
        }
    }

    // ---- Inputs ----
    private final int n;                 // structural variables
    private final int m;                 // constraints
    private final double[] c;            // objective (length n)
    private final ConSense[] senses;
    private final double[] rhs;
    private final double[][] A;         // m x n structural coefficients

    // ---- Working tableau ----
    private int totalCols;              // structural + slack/surplus + artificial
    private double[][] T;               // m rows (constraints) x (totalCols+1); last col = RHS
    private int[] basis;                // basis[i] = column index basic in constraint row i
    private int[] colType;              // 0=structural, 1=slack/surplus, 2=artificial
    private double[] colCost;           // current objective coefficient of each column (phase-dependent)
    private double[] costRow;           // reduced costs of each column (length totalCols)
    private double z;                   // current objective value
    private double[][] AnFull;          // normalized full constraint matrix (before pivoting), for dual recovery
    private final double EPS = 1e-9;

    public LPSolver(int numCols, int numRows, double[] objCoeffs,
                    ConSense[] senses, double[] rhs) {
        this.n = numCols;
        this.m = numRows;
        this.c = objCoeffs.clone();
        this.senses = senses.clone();
        this.rhs = rhs.clone();
        this.A = new double[m][n];
    }

    public void setConstraintCoeff(int row, int col, double value) {
        A[row][col] = value;
    }

    public Result solve() {
        if (m == 0 || n == 0) {
            return new Result(0.0, new double[n], new double[0], true, true);
        }
        buildTableau();

        // ---- Phase 1: drive artificial variables out ----
        if (!phase1()) {
            return new Result(Double.NaN, new double[n], new double[m], false, false);
        }

        // ---- Phase 2: optimize original objective ----
        for (int j = 0; j < totalCols; j++) colCost[j] = (colType[j] == 0) ? c[j] : 0.0;
        z = 0.0;
        for (int i = 0; i < m; i++) {
            if (colType[basis[i]] == 0) z += colCost[basis[i]] * T[i][totalCols];
        }
        updateCostRow();
        simplexLoop();

        double[] primal = extractPrimal();
        double[] duals = extractDuals();
        return new Result(z, primal, duals, true, true);
    }

    // =====================================================================
    // Tableau construction
    // =====================================================================

    private void buildTableau() {
        // Normalise rows so that RHS >= 0 (flip sense & multiply row by -1 if needed)
        double[][] An = new double[m][n];
        ConSense[] sn = new ConSense[m];
        double[] bn = new double[m];
        for (int i = 0; i < m; i++) {
            sn[i] = senses[i];
            bn[i] = rhs[i];
            for (int j = 0; j < n; j++) An[i][j] = A[i][j];
            if (rhs[i] < 0) {
                bn[i] = -rhs[i];
                for (int j = 0; j < n; j++) An[i][j] = -A[i][j];
                sn[i] = (senses[i] == ConSense.LE) ? ConSense.GE
                        : (senses[i] == ConSense.GE) ? ConSense.LE : ConSense.EQ;
            }
        }

        // Count extra columns
        int slackCount = 0;
        int artificialCount = 0;
        for (int i = 0; i < m; i++) {
            if (sn[i] == ConSense.EQ) { artificialCount++; }
            else if (sn[i] == ConSense.GE) { slackCount++; artificialCount++; }
            else { slackCount++; } // LE
        }

        totalCols = n + slackCount + artificialCount;
        T = new double[m][totalCols + 1];
        colType = new int[totalCols];
        colCost = new double[totalCols];
        costRow = new double[totalCols];
        basis = new int[m];

        // Fill structural columns
        for (int j = 0; j < n; j++) {
            colType[j] = 0;
            colCost[j] = c[j];
            for (int i = 0; i < m; i++) T[i][j] = An[i][j];
        }

        int col = n;
        for (int i = 0; i < m; i++) {
            if (sn[i] == ConSense.LE) {
                // slack +1, basic
                colType[col] = 1; colCost[col] = 0;
                T[i][col] = 1.0;
                basis[i] = col;
                col++;
            } else if (sn[i] == ConSense.GE) {
                // surplus -1, artificial +1 (basic)
                colType[col] = 1; colCost[col] = 0;
                T[i][col] = -1.0;
                col++;
                colType[col] = 2; colCost[col] = 0;
                T[i][col] = 1.0;
                basis[i] = col;
                col++;
            } else { // EQ
                colType[col] = 2; colCost[col] = 0;
                T[i][col] = 1.0;
                basis[i] = col;
                col++;
            }
        }

        for (int i = 0; i < m; i++) T[i][totalCols] = bn[i];

        // Store the normalized full constraint matrix (before any pivoting) so
        // that the duals can be recovered exactly from the optimal basis.
        AnFull = new double[m][totalCols];
        for (int i = 0; i < m; i++) System.arraycopy(T[i], 0, AnFull[i], 0, totalCols);
    }

    // =====================================================================
    // Reduced-cost helpers
    // =====================================================================

    /** costRow[j] = colCost[j] - sum_i colCost[basis[i]] * T[i][j]. */
    private void updateCostRow() {
        for (int j = 0; j < totalCols; j++) {
            double sum = 0.0;
            for (int i = 0; i < m; i++) {
                sum += colCost[basis[i]] * T[i][j];
            }
            costRow[j] = colCost[j] - sum;
        }
    }

    // =====================================================================
    // Simplex loop (Bland's rule)
    // =====================================================================

    private void simplexLoop() {
        while (true) {
            updateCostRow();
            // Entering: first column with negative reduced cost (Bland's rule).
            // Artificial columns must never re-enter (they are only used in phase 1).
            int entering = -1;
            for (int j = 0; j < totalCols; j++) {
                if (colType[j] == 2) continue;
                if (costRow[j] < -EPS) { entering = j; break; }
            }
            if (entering < 0) return; // optimal

            // Ratio test
            int leaving = -1;
            double minRatio = Double.POSITIVE_INFINITY;
            for (int i = 0; i < m; i++) {
                double a = T[i][entering];
                if (a > EPS) {
                    double ratio = T[i][totalCols] / a;
                    if (ratio < minRatio - 1e-12
                            || (Math.abs(ratio - minRatio) < 1e-12
                                && (leaving < 0 || basis[i] < basis[leaving]))) {
                        minRatio = ratio;
                        leaving = i;
                    }
                }
            }
            if (leaving < 0) {
                // Unbounded; stop (no finite improvement along this ray).
                return;
            }
            double theta = minRatio;
            z += costRow[entering] * theta; // costRow<0 -> z decreases
            pivot(leaving, entering);
        }
    }

    private void pivot(int row, int col) {
        double pivotVal = T[row][col];
        for (int j = 0; j <= totalCols; j++) T[row][j] /= pivotVal;
        for (int i = 0; i < m; i++) {
            if (i == row) continue;
            double factor = T[i][col];
            if (Math.abs(factor) < EPS) continue;
            for (int j = 0; j <= totalCols; j++) {
                T[i][j] -= factor * T[row][j];
            }
        }
        basis[row] = col;
    }

    // =====================================================================
    // Phase 1
    // =====================================================================

    private boolean phase1() {
        // Minimise sum of artificials.
        for (int j = 0; j < totalCols; j++) colCost[j] = (colType[j] == 2) ? 1.0 : 0.0;
        z = 0.0;
        for (int i = 0; i < m; i++) {
            if (colType[basis[i]] == 2) z += T[i][totalCols];
        }
        simplexLoop();

        // The phase-1 objective z equals the sum of (basic) artificial-variable
        // values.  If z > 0 the artificials cannot all be driven to zero, so the
        // original problem is INFEASIBLE.  (Pivoting an artificial out with a
        // negative pivot element would only hide this by creating a negative
        // basic variable, so we must NOT do that.)
        if (z > 1e-6) return false;

        // z ~ 0: any artificial still basic is degenerate (value 0).  Drive it out
        // of the basis using any eligible non-artificial column (rhs stays 0, so
        // feasibility is preserved).
        for (int i = 0; i < m; i++) {
            if (colType[basis[i]] == 2) {
                for (int j = 0; j < totalCols; j++) {
                    if (colType[j] != 2 && Math.abs(T[i][j]) > EPS) {
                        pivot(i, j);
                        break;
                    }
                }
            }
        }
        return true;
    }

    // =====================================================================
    // Solution extraction
    // =====================================================================

    private double[] extractPrimal() {
        double[] x = new double[n];
        for (int i = 0; i < m; i++) {
            int bj = basis[i];
            if (colType[bj] == 0) { // structural basic
                x[bj] = Math.max(0.0, T[i][totalCols]);
            }
        }
        return x;
    }

    /**
     * Recover duals from the optimal basis.
     *
     * Let B be the m&times;m basis matrix (columns = normalized columns of the
     * basic variables) and c_B the objective coefficients of the basic
     * variables.  The dual vector y satisfies y^T B = c_B^T, i.e. B^T y = c_B.
     * We solve this (small, full-rank) linear system directly.  This is exact
     * for any optimal basis, unlike the naive y_i = colCost[basis[i]] which is
     * only correct when B is the identity (degenerate).
     */
    private double[] extractDuals() {
        double[] y = new double[m];
        if (AnFull == null) return y;

        double[][] B = new double[m][m];   // B[i][k] = (normalized) coeff of basic var k in row i
        double[] cB = new double[m];        // c_B[k] = objective coeff of basic var k
        for (int k = 0; k < m; k++) {
            int bj = basis[k];
            cB[k] = colCost[bj];
            for (int i = 0; i < m; i++) B[i][k] = AnFull[i][bj];
        }

        // Solve B^T y = cB  ->  M y = cB with M[i][k] = B[k][i].
        double[][] M = new double[m][m];
        for (int i = 0; i < m; i++)
            for (int k = 0; k < m; k++)
                M[i][k] = B[k][i];
        return solveLinearSystem(M, cB);
    }

    /** Solve M y = b by Gaussian elimination with partial pivoting. */
    private static double[] solveLinearSystem(double[][] A, double[] b) {
        int n = b.length;
        double[][] M = new double[n][n + 1];
        for (int i = 0; i < n; i++) {
            System.arraycopy(A[i], 0, M[i], 0, n);
            M[i][n] = b[i];
        }
        for (int col = 0; col < n; col++) {
            int piv = col;
            for (int r = col + 1; r < n; r++) {
                if (Math.abs(M[r][col]) > Math.abs(M[piv][col])) piv = r;
            }
            if (Math.abs(M[piv][col]) < 1e-12) continue; // singular row: leave as is
            double[] tmp = M[piv]; M[piv] = M[col]; M[col] = tmp;
            double d = M[col][col];
            for (int j = col; j <= n; j++) M[col][j] /= d;
            for (int r = 0; r < n; r++) {
                if (r == col) continue;
                double f = M[r][col];
                if (Math.abs(f) < 1e-12) continue;
                for (int j = col; j <= n; j++) M[r][j] -= f * M[col][j];
            }
        }
        double[] x = new double[n];
        for (int i = 0; i < n; i++) x[i] = M[i][n];
        return x;
    }
}
