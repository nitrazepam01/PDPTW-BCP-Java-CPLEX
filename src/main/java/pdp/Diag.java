package pdp;

import pdp.data.*;
import pdp.colgen.*;
import pdp.labeling.*;
import pdp.cuts.*;

import java.io.*;
import java.util.*;

/**
 * Diagnostic harness for RMP + pricing on a single instance.
 *
 * Usage: java pdp.Diag [instance_file] [log_file]
 *        Defaults: PDPTW_instances/RC/AA30_12.ll  diag_log.txt
 */
public class Diag {
    static PrintWriter log;
    static void log(String s) {
        log.println(s);
        log.flush();
    }

    public static void main(String[] args) throws Exception {
        String file = args.length > 0 ? args[0] : "PDPTW_instances/RC/AA30_12.ll";
        String logPath = args.length > 1 ? args[1] : "diag_log.txt";

        log = new PrintWriter(new FileWriter(logPath), true);
        log("DIAG START");
        // Watchdog: force halt after 15s.
        new Thread(() -> {
            try { Thread.sleep(15000); } catch (InterruptedException e) {}
            log("WATCHDOG TIMEOUT - halting");
            Runtime.getRuntime().halt(2);
        }).start();

        log("Loading " + file);
        PDPTWInstance instance = PDPTWInstance.loadFromFile(file);
        log("Loaded: " + instance);

        long t0 = System.currentTimeMillis();
        MasterProblem master = new MasterProblem(instance);
        int numReq = instance.getNumRequests();
        int[] empty = new int[]{instance.getStartDepotIndex(), instance.getEndDepotIndex()};
        double ec = instance.getTravelTime(instance.getStartDepotIndex(), instance.getEndDepotIndex());
        master.addColumn(new Column(0, empty, ec, 0, instance));
        for (int r = 0; r < numReq; r++) {
            int p = instance.getPickupIndex(r), d = instance.getDeliveryIndex(r);
            int[] rt = new int[]{instance.getStartDepotIndex(), p, d, instance.getEndDepotIndex()};
            double c = instance.getTravelTime(instance.getStartDepotIndex(), p)
                    + instance.getTravelTime(p, d) + instance.getTravelTime(d, instance.getEndDepotIndex());
            master.addColumn(new Column(1 + r, rt, c, 0, instance));
        }
        log("Solving RMP...");
        double v = master.solve();
        log("RMP value=" + v + " time=" + (System.currentTimeMillis() - t0) + "ms");

        NGRouteManager ng = null; // elementary (NG disabled) for small-instance test
        BidirectionalLabelingSolver pricing = new BidirectionalLabelingSolver(instance, ng);
        double[] reqDuals = master.getRequestDuals();
        double fleetDual = master.getFleetDual();
        log("reqDuals=" + Arrays.toString(reqDuals) + " fleetDual=" + fleetDual);
        pricing.setDualPrices(reqDuals, fleetDual);
        pricing.setCuts(master.getActiveCuts());

        log("Solving pricing...");
        long t1 = System.currentTimeMillis();
        BidirectionalLabelingSolver.PricingResult pricingResult = pricing.solvePricing();
        List<BidirectionalLabelingSolver.PricingRoute> routes = pricingResult.getRoutes();
        log("Pricing done: " + routes.size() + " routes, termination="
                + pricingResult.getTermination() + ", exhaustive=" + pricingResult.isExhaustive()
                + ", time=" + (System.currentTimeMillis() - t1) + "ms");
        log("Pricing limits=" + pricingResult.getTriggeredLimits()
                + " bestRC=" + pricingResult.getBestReducedCost()
                + " mergePairs=" + pricingResult.getStats().getMergePairsChecked());
        log("Pricing strategy=" + pricingResult.getStats().getPricingStrategy()
                + " dominance=" + pricingResult.getStats().getForwardDominanceMode()
                + "/" + pricingResult.getStats().getBackwardDominanceMode()
                + " halfway=" + pricingResult.getStats().getHalfwayTime()
                + " bounds=" + pricingResult.getStats().getBackwardHalfwayBoundary()
                + ".." + pricingResult.getStats().getForwardHalfwayBoundary()
                + " updates=" + pricingResult.getStats().getForwardHalfwayUpdates()
                + "/" + pricingResult.getStats().getBackwardHalfwayUpdates()
                + " directions=" + pricingResult.getStats().getForwardDirectionSelections()
                + "/" + pricingResult.getStats().getBackwardDirectionSelections()
                + " ties=" + pricingResult.getStats().getDirectionSelectionTies()
                + " maxPending=" + pricingResult.getStats().getMaxForwardPendingLabels()
                + "/" + pricingResult.getStats().getMaxBackwardPendingLabels()
                + " boundaryAccepted="
                + pricingResult.getStats().getForwardBoundaryLabelsAccepted()
                + "/" + pricingResult.getStats().getBackwardBoundaryLabelsAccepted()
                + " forwardMergeCandidates="
                + pricingResult.getStats().getForwardMergeCandidates());
        for (BidirectionalLabelingSolver.PricingRoute pr : routes) {
            log("  rc=" + String.format("%.3f", pr.reducedCost) + " nodes=" + Arrays.toString(pr.nodes));
        }
        log("DIAG DONE");
        log.close();
        Runtime.getRuntime().halt(0);
    }
}
