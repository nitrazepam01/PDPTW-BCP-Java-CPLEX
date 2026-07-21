package pdp.colgen;

import java.util.List;

/**
 * Selects CPLEX or the built-in {@link LPSolver} fallback for the RMP.
 */
public final class LpSolverBackend {

    private static Boolean cplexAvailable;
    private static boolean loggedCplex;
    private static boolean loggedFallback;

    private LpSolverBackend() {}

    public static boolean isCplexAvailable() {
        if (cplexAvailable == null) {
            try {
                Class.forName("ilog.cplex.IloCplex");
                cplexAvailable = true;
            } catch (ClassNotFoundException e) {
                cplexAvailable = false;
            }
        }
        return cplexAvailable;
    }

    /**
     * Solve the RMP LP. Tries CPLEX first; falls back to LPSolver on failure.
     *
     * @param coefficients column-major: coefficients.get(k)[c] = a_{c,k}
     */
    public static LPSolver.Result solve(int numCols, int numCons, double[] obj,
                                        LPSolver.ConSense[] senses, double[] rhs,
                                        List<double[]> coefficients) {
        double[][] A = buildConstraintMatrix(numCols, numCons, coefficients);

        if (isCplexAvailable()) {
            try {
                LPSolver.Result result = CplexLPSolver.solve(numCols, numCons, obj, senses, rhs, A);
                if (result.feasible && result.optimal) {
                    if (!loggedCplex) {
                        System.out.println("[RMP] using CPLEX");
                        loggedCplex = true;
                    }
                    return result;
                }
            } catch (UnsatisfiedLinkError | Exception e) {
                cplexAvailable = false;
            }
        }

        if (!loggedFallback) {
            System.out.println("[RMP] using LPSolver fallback");
            loggedFallback = true;
        }
        return solveWithFallback(numCols, numCons, obj, senses, rhs, A);
    }

    private static double[][] buildConstraintMatrix(int numCols, int numCons,
                                                      List<double[]> coefficients) {
        double[][] A = new double[numCons][numCols];
        for (int k = 0; k < numCols && k < coefficients.size(); k++) {
            double[] col = coefficients.get(k);
            for (int c = 0; c < numCons && c < col.length; c++) {
                A[c][k] = col[c];
            }
        }
        return A;
    }

    private static LPSolver.Result solveWithFallback(int numCols, int numCons, double[] obj,
                                                     LPSolver.ConSense[] senses, double[] rhs,
                                                     double[][] A) {
        LPSolver solver = new LPSolver(numCols, numCons, obj, senses, rhs);
        for (int c = 0; c < numCons; c++) {
            for (int k = 0; k < numCols; k++) {
                if (Math.abs(A[c][k]) > 1e-10) {
                    solver.setConstraintCoeff(c, k, A[c][k]);
                }
            }
        }
        return solver.solve();
    }
}
