package pdp.colgen;

import ilog.concert.IloException;
import ilog.concert.IloLinearNumExpr;
import ilog.concert.IloNumVar;
import ilog.concert.IloRange;
import ilog.cplex.IloCplex;

/**
 * LP solver using IBM ILOG CPLEX for the RMP in column generation.
 * Same problem form as {@link LPSolver}: min c^T x s.t. A x {=,<=,>=} b, x >= 0.
 */
public class CplexLPSolver {

    private static final double EPS = 1e-9;

    public static LPSolver.Result solve(int numCols, int numRows, double[] objCoeffs,
                                         LPSolver.ConSense[] senses, double[] rhs,
                                         double[][] A) {
        if (numRows == 0 || numCols == 0) {
            return new LPSolver.Result(0.0, new double[numCols], new double[0], true, true);
        }

        IloCplex cplex = null;
        try {
            cplex = new IloCplex();
            cplex.setOut(null);
            cplex.setWarning(null);

            IloNumVar[] x = cplex.numVarArray(numCols, 0.0, Double.MAX_VALUE);

            IloLinearNumExpr obj = cplex.linearNumExpr();
            for (int k = 0; k < numCols; k++) {
                obj.addTerm(objCoeffs[k], x[k]);
            }
            cplex.addMinimize(obj);

            IloRange[] constraints = new IloRange[numRows];
            for (int i = 0; i < numRows; i++) {
                IloLinearNumExpr expr = cplex.linearNumExpr();
                for (int k = 0; k < numCols; k++) {
                    if (Math.abs(A[i][k]) > EPS) {
                        expr.addTerm(A[i][k], x[k]);
                    }
                }
                constraints[i] = switch (senses[i]) {
                    case GE -> cplex.addGe(expr, rhs[i]);
                    case LE -> cplex.addLe(expr, rhs[i]);
                    case EQ -> cplex.addEq(expr, rhs[i]);
                };
            }

            if (!cplex.solve()) {
                return new LPSolver.Result(Double.NaN, new double[numCols], new double[numRows],
                        false, false);
            }

            double objVal = cplex.getObjValue();
            double[] primal = cplex.getValues(x);
            double[] duals = cplex.getDuals(constraints);

            return new LPSolver.Result(objVal, primal, duals, true, true);
        } catch (IloException e) {
            return new LPSolver.Result(Double.NaN, new double[numCols], new double[numRows],
                    false, false);
        } finally {
            if (cplex != null) {
                cplex.end();
            }
        }
    }
}
