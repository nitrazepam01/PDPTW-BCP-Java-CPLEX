package pdp.colgen;

import pdp.colgen.LPSolver.ConSense;

/**
 * Temporary unit test for LPSolver dual extraction.
 * Verifies the example: min 4x+5y s.t. x+y>=2, x+2y>=3 -> obj=9, x=[1,1], duals=[3,1].
 */
public class LPSolverTest {
    public static void main(String[] args) {
        // min 4x + 5y
        // s.t. x + y >= 2   (GE)
        //      x + 2y >= 3  (GE)
        int n = 2, m = 2;
        double[] c = {4.0, 5.0};
        ConSense[] senses = {ConSense.GE, ConSense.GE};
        double[] rhs = {2.0, 3.0};
        LPSolver solver = new LPSolver(n, m, c, senses, rhs);
        solver.setConstraintCoeff(0, 0, 1.0);
        solver.setConstraintCoeff(0, 1, 1.0);
        solver.setConstraintCoeff(1, 0, 1.0);
        solver.setConstraintCoeff(1, 1, 2.0);
        LPSolver.Result res = solver.solve();
        System.out.printf("feasible=%b optimal=%b obj=%.4f%n", res.feasible, res.optimal, res.objectiveValue);
        System.out.printf("x=[%.4f, %.4f] (expect [1,1])%n", res.primal[0], res.primal[1]);
        System.out.printf("duals=[%.4f, %.4f] (expect [3,1])%n", res.duals[0], res.duals[1]);

        // Second test: min 2x + 3y
        // s.t. x + y >= 1  (GE)
        //      x <= 2      (LE)
        //      y <= 2      (LE)
        // Optimal x=1,y=0? check: x+y>=1, x<=2,y<=2. min 2x+3y: y=0,x=1 -> cost 2.
        //   but also x=0,y=1 -> cost 3. So opt (1,0) cost 2.
        // Dual: max 1*p + 2*q + 2*r s.t. p+q<=2, p+r<=3, p>=0,q<=0,r<=0.
        //   (1,0): c0 tight (x+y=1), c1 loose (x=1<2), c2 loose (y=0<2). So p>0,q=0,r=0.
        //   p+q=2 -> p=2. obj=2. duals p=2,q=0,r=0.
        int n2 = 2, m2 = 3;
        double[] c2 = {2.0, 3.0};
        ConSense[] s2 = {ConSense.GE, ConSense.LE, ConSense.LE};
        double[] r2 = {1.0, 2.0, 2.0};
        LPSolver s2solver = new LPSolver(n2, m2, c2, s2, r2);
        s2solver.setConstraintCoeff(0, 0, 1.0);
        s2solver.setConstraintCoeff(0, 1, 1.0);
        s2solver.setConstraintCoeff(1, 0, 1.0);
        s2solver.setConstraintCoeff(2, 1, 1.0);
        LPSolver.Result r2res = s2solver.solve();
        System.out.printf("%nfeasible=%b obj=%.4f (expect 2)%n", r2res.feasible, r2res.objectiveValue);
        System.out.printf("x=[%.4f, %.4f] (expect [1,0])%n", r2res.primal[0], r2res.primal[1]);
        System.out.printf("duals=[%.4f, %.4f, %.4f] (expect [2,0,0])%n",
                r2res.duals[0], r2res.duals[1], r2res.duals[2]);

        // Infeasibility test: min x  s.t. x >= 2, x <= 1  -> infeasible
        int n3 = 1, m3 = 2;
        double[] c3 = {1.0};
        ConSense[] s3 = {ConSense.GE, ConSense.LE};
        double[] r3 = {2.0, 1.0};
        LPSolver s3solver = new LPSolver(n3, m3, c3, s3, r3);
        s3solver.setConstraintCoeff(0, 0, 1.0);
        s3solver.setConstraintCoeff(1, 0, 1.0);
        LPSolver.Result r3res = s3solver.solve();
        System.out.printf("%nINFEASIBLE-TEST feasible=%b (expect false)%n", r3res.feasible);
        if (r3res.feasible) {
            System.out.println("  BUG: infeasible problem reported feasible!");
        } else {
            System.out.println("  OK: infeasibility detected");
        }
    }
}
