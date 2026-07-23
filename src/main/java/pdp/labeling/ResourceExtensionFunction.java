package pdp.labeling;

import pdp.data.*;
import pdp.branching.BranchingRule;
import pdp.cuts.CutManager;
import pdp.cuts.SubsetRowCut;

import java.util.*;

/**
 * Resource extension functions (REFs) for the PDPTW pricing subproblem.
 *
 * Implements the &alpha;-split reduced-cost extension of Gschwind et al. (2018):
 *   arcRC(from,to) = t_{from,to}
 *                    - 0.5 * split(from,&alpha;) - 0.5 * split(to,&alpha;)
 *   split(vertex,&alpha;) = &mu;                       (depot)
 *                          &alpha; &middot; &pi;_r       (pickup of r)
 *                          (1-&alpha;) &middot; &pi;_r   (delivery of r)
 * Forward labels use &alpha;=1, backward labels &alpha;=0.  Subset-Row cut
 * duals (&sigma;) are incorporated through the per-cut relevant-visit count,
 * and the NG-route relaxation (Section 4.1) is handled through the critical set.
 */
public class ResourceExtensionFunction {

    public static final double FORWARD_ALPHA = 1.0;
    public static final double BACKWARD_ALPHA = 0.0;
    private static final double EPS = 1e-9;

    private final PDPTWInstance instance;
    private final NGRouteManager ngManager;
    private final boolean durationResourceActive;

    private double[] requestDuals;   // indexed by request id
    private double fleetDual;        // mu
    private List<SubsetRowCut> cuts = new ArrayList<>();
    private List<CutManager.RobustRow> robustRows = new ArrayList<>();
    private List<BranchingRule> branchingRules = new ArrayList<>();
    private double[] branchingDuals = new double[0];
    private boolean zeroTravelCost;
    private double[][] forwardArcCosts;
    private double[][] backwardArcCosts;
    private double[][] forwardRepairDelta;
    private double[][] backwardRepairDelta;

    public ResourceExtensionFunction(PDPTWInstance instance, NGRouteManager ngManager) {
        this.instance = instance;
        this.ngManager = ngManager;
        double durationDeadline = instance.getStartDepot().getReadyTime()
                + instance.getMaxRouteDuration();
        this.durationResourceActive = instance.getMaxRouteDuration() > EPS
                && durationDeadline < instance.getEndDepot().getDueTime() - EPS;
        this.requestDuals = new double[instance.getNumRequests()];
        this.fleetDual = 0.0;
        this.zeroTravelCost = false;
        rebuildArcCosts();
    }

    public boolean isDurationResourceActive() {
        return durationResourceActive;
    }

    public void setZeroTravelCost(boolean zeroTravelCost) {
        if (this.zeroTravelCost == zeroTravelCost) return;
        this.zeroTravelCost = zeroTravelCost;
        rebuildArcCosts();
    }

    public void setDuals(double[] requestDuals, double fleetDual) {
        this.requestDuals = requestDuals.clone();
        this.fleetDual = fleetDual;
        rebuildArcCosts();
    }

    public void setCuts(List<SubsetRowCut> cuts) {
        this.cuts = (cuts == null) ? new ArrayList<>() : new ArrayList<>(cuts);
    }

    public void setRobustRows(List<CutManager.RobustRow> robustRows) {
        this.robustRows = robustRows == null
                ? new ArrayList<>() : new ArrayList<>(robustRows);
        rebuildArcCosts();
    }

    public void setBranchingRules(List<BranchingRule> rules) {
        this.branchingRules = rules == null
                ? new ArrayList<>() : new ArrayList<>(rules);
        if (branchingDuals.length != branchingRules.size()) {
            branchingDuals = new double[branchingRules.size()];
        }
        rebuildArcCosts();
    }

    public void setBranchingDuals(double[] duals) {
        this.branchingDuals = duals == null ? new double[0] : duals.clone();
        rebuildArcCosts();
    }

    // =====================================================================
    // Split vertex dual
    // =====================================================================

    private double splitVertexDual(int vertexId, double alpha) {
        if (vertexId == instance.getStartDepotIndex() || vertexId == instance.getEndDepotIndex()) {
            return fleetDual;
        }
        Node node = instance.getNode(vertexId);
        int r = node.getRequestId();
        if (r < 0 || r >= requestDuals.length) return 0.0;
        double pi = requestDuals[r];
        if (node.isPickup()) return alpha * pi;
        if (node.isDelivery()) return (1.0 - alpha) * pi;
        return 0.0;
    }

    private double rawArcReducedCost(int from, int to, double alpha) {
        double objectiveArcCost = 0.0;
        if (!zeroTravelCost) {
            objectiveArcCost = instance.getTravelTime(from, to);
            if (from == instance.getStartDepotIndex()) {
                objectiveArcCost += 0.5 * instance.getVehicleFixedCost();
            }
            if (to == instance.getEndDepotIndex()) {
                objectiveArcCost += 0.5 * instance.getVehicleFixedCost();
            }
        }
        double value = objectiveArcCost
                - 0.5 * splitVertexDual(from, alpha)
                - 0.5 * splitVertexDual(to, alpha);
        for (CutManager.RobustRow row : robustRows) {
            value += row.getReducedCostContribution(from, to);
        }
        for (int b = 0; b < branchingRules.size(); b++) {
            if (b < branchingDuals.length) {
                value -= branchingDuals[b]
                        * branchingRules.get(b).getArcCoefficient(from, to, instance);
            }
        }
        return value;
    }

    private double arcReducedCost(int from, int to, double alpha) {
        return alpha == FORWARD_ALPHA
                ? forwardArcCosts[from][to] : backwardArcCosts[from][to];
    }

    private void rebuildArcCosts() {
        int n = instance.getNumNodes();
        double[][] rawForward = new double[n][n];
        double[][] rawBackward = new double[n][n];
        forwardArcCosts = new double[n][n];
        backwardArcCosts = new double[n][n];
        forwardRepairDelta = new double[n][n];
        backwardRepairDelta = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                rawForward[i][j] = rawArcReducedCost(i, j, FORWARD_ALPHA);
                rawBackward[i][j] = rawArcReducedCost(i, j, BACKWARD_ALPHA);
            }
        }

        double[] forwardPotential = new double[n];
        double[] backwardPotential = new double[n];
        if (hasAdditionalArcDuals()) {
            for (int r = 0; r < instance.getNumRequests(); r++) {
                int pickup = instance.getPickupIndex(r);
                int delivery = instance.getDeliveryIndex(r);
                double thetaForward = maxTriangleViolation(rawForward, delivery);
                forwardPotential[pickup] -= 0.5 * thetaForward;
                forwardPotential[delivery] += 0.5 * thetaForward;

                double thetaBackward = maxTriangleViolation(rawBackward, pickup);
                backwardPotential[pickup] += 0.5 * thetaBackward;
                backwardPotential[delivery] -= 0.5 * thetaBackward;
            }
        }

        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                forwardRepairDelta[i][j] = forwardPotential[i] + forwardPotential[j];
                backwardRepairDelta[i][j] = backwardPotential[i] + backwardPotential[j];
                forwardArcCosts[i][j] = rawForward[i][j] + forwardRepairDelta[i][j];
                backwardArcCosts[i][j] = rawBackward[i][j] + backwardRepairDelta[i][j];
            }
        }
    }

    private boolean hasAdditionalArcDuals() {
        if (!robustRows.isEmpty()) return true;
        for (int b = 0; b < branchingRules.size() && b < branchingDuals.length; b++) {
            if (branchingRules.get(b).supportsPricingDual()
                    && Math.abs(branchingDuals[b]) > EPS) return true;
        }
        return false;
    }

    private static double maxTriangleViolation(double[][] costs, int detourVertex) {
        double theta = 0.0;
        for (int i = 0; i < costs.length; i++) {
            for (int k = 0; k < costs.length; k++) {
                theta = Math.max(theta,
                        costs[i][k] - costs[i][detourVertex] - costs[detourVertex][k]);
            }
        }
        return Math.max(0.0, theta);
    }

    /** Remove the DTI/PTI potential terms accumulated by two partial paths. */
    public double mergeRepairCorrection(List<Integer> forwardPath, List<Integer> backwardPath) {
        return -pathRepairContribution(forwardPath, forwardRepairDelta)
                - pathRepairContribution(backwardPath, backwardRepairDelta);
    }

    private static double pathRepairContribution(List<Integer> path, double[][] delta) {
        if (path == null) return 0.0;
        double value = 0.0;
        for (int i = 1; i < path.size(); i++) {
            value += delta[path.get(i - 1)][path.get(i)];
        }
        return value;
    }

    public int countForwardDtiViolations(double tolerance) {
        int violations = 0;
        for (int r = 0; r < instance.getNumRequests(); r++) {
            int delivery = instance.getDeliveryIndex(r);
            if (maxTriangleViolation(forwardArcCosts, delivery) > tolerance) violations++;
        }
        return violations;
    }

    public int countBackwardPtiViolations(double tolerance) {
        int violations = 0;
        for (int r = 0; r < instance.getNumRequests(); r++) {
            int pickup = instance.getPickupIndex(r);
            if (maxTriangleViolation(backwardArcCosts, pickup) > tolerance) violations++;
        }
        return violations;
    }

    /** Verification view of the repaired forward arc cost. */
    public double getForwardArcReducedCost(int from, int to) {
        return forwardArcCosts[from][to];
    }

    /** Verification view of the repaired backward arc cost. */
    public double getBackwardArcReducedCost(int from, int to) {
        return backwardArcCosts[from][to];
    }

    public double repairedRouteDelta(int[] route, boolean forward) {
        double[][] delta = forward ? forwardRepairDelta : backwardRepairDelta;
        double value = 0.0;
        if (route == null) return value;
        for (int i = 1; i < route.length; i++) {
            value += delta[route[i - 1]][route[i]];
        }
        return value;
    }

    // =====================================================================
    // Forward extension
    // =====================================================================

    public Label extendForward(Label label, int nextVertexId) {
        int last = label.getCurrentNode();
        if (nextVertexId == instance.getStartDepotIndex()) return null;

        Node next = instance.getNode(nextVertexId);
        BitSet completed = (BitSet) label.getCompleted().clone();
        BitSet open = (BitSet) label.getOpen().clone();
        BitSet ngCrit = (BitSet) label.getNgCrit().clone();

        if (nextVertexId == instance.getEndDepotIndex()) {
            if (!open.isEmpty() || completed.isEmpty()) return null;
        } else if (next.isPickup()) {
            int r = next.getRequestId();
            if (open.get(r) || completed.get(r)) return null;
            // NG feasibility: cannot revisit a request in the critical set
            if (ngManager != null && ngCrit.get(r)) return null;
            open.set(r);
            if (ngManager != null) ngCrit = ngManager.updateCriticalSet(ngCrit, nextVertexId);
        } else if (next.isDelivery()) {
            int r = next.getRequestId();
            if (!open.get(r)) return null;
            open.clear(r);
            completed.set(r);
            if (ngManager != null) ngCrit.clear(r);
        } else {
            return null;
        }

        double arrival = label.getTime() + instance.getNode(last).getServiceTime()
                + instance.getTravelTime(last, nextVertexId);
        double time = Math.max(arrival, next.getReadyTime());
        if (time > next.getDueTime() + EPS) return null;

        double maxDuration = instance.getMaxRouteDuration();
        if (maxDuration > EPS) {
            double elapsed = time - instance.getStartDepot().getReadyTime();
            if (elapsed > maxDuration + EPS) return null;
        }

        double load = label.getLoad() + next.getLoad();
        if (load < -EPS || load > instance.getVehicleCapacity() + EPS) return null;

        double rc = label.getReducedCost() + arcReducedCost(last, nextVertexId, FORWARD_ALPHA);
        int[] visits = label.getSrVisits().clone();
        for (int c = 0; c < cuts.size(); c++) {
            SubsetRowCut cut = cuts.get(c);
            int before = visits[c];
            int after = before;
            if (next.isPickup() && cut.containsRequest(next.getRequestId())) after = before + 1;
            visits[c] = after;
            rc += cut.transitionAdjustment(before, after);
        }

        List<Integer> path = label.getVertexIds();
        path.add(nextVertexId);
        return new Label(true, nextVertexId, rc, time, load, completed, open, ngCrit, visits, path);
    }

    // =====================================================================
    // Backward extension
    // =====================================================================

    public Label extendBackward(Label label, int previousVertexId) {
        int first = label.getCurrentNode();
        if (previousVertexId == instance.getEndDepotIndex()) return null;

        Node prev = instance.getNode(previousVertexId);
        BitSet completed = (BitSet) label.getCompleted().clone();
        BitSet open = (BitSet) label.getOpen().clone();
        BitSet ngCrit = (BitSet) label.getNgCrit().clone();

        if (previousVertexId == instance.getStartDepotIndex()) {
            if (!open.isEmpty() || completed.isEmpty()) return null;
        } else if (prev.isDelivery()) {
            int r = prev.getRequestId();
            if (open.get(r) || completed.get(r)) return null;
            if (ngManager != null && ngCrit.get(r)) return null;
            open.set(r);
            if (ngManager != null) ngCrit = ngManager.updateCriticalSet(ngCrit, previousVertexId);
        } else if (prev.isPickup()) {
            int r = prev.getRequestId();
            if (!open.get(r)) return null;
            open.clear(r);
            completed.set(r);
            if (ngManager != null) ngCrit.clear(r);
        } else {
            return null;
        }

        double latest = Math.min(prev.getDueTime(),
                label.getTime() - prev.getServiceTime() - instance.getTravelTime(previousVertexId, first));
        if (latest < prev.getReadyTime() - EPS) return null;

        double suffixTransitTime = label.getSuffixTransitTime();
        double suffixReadyFloor = label.getSuffixReadyFloor();
        if (durationResourceActive) {
            double arcTransit = prev.getServiceTime()
                    + instance.getTravelTime(previousVertexId, first);
            suffixReadyFloor = Math.max(
                    instance.getNode(first).getReadyTime() + suffixTransitTime,
                    suffixReadyFloor);
            suffixTransitTime += arcTransit;
        }

        double load = label.getLoad() - instance.getNode(label.getCurrentNode()).getLoad();
        if (load < -EPS || load > instance.getVehicleCapacity() + EPS) return null;

        double rc = label.getReducedCost() + arcReducedCost(previousVertexId, first, BACKWARD_ALPHA);
        int[] visits = label.getSrVisits().clone();
        for (int c = 0; c < cuts.size(); c++) {
            SubsetRowCut cut = cuts.get(c);
            int before = visits[c];
            int after = before;
            if (prev.isDelivery() && cut.containsRequest(prev.getRequestId())) after = before + 1;
            visits[c] = after;
            rc += cut.transitionAdjustment(before, after);
        }

        List<Integer> path = new ArrayList<>();
        path.add(previousVertexId);
        path.addAll(label.getVertexIds());
        return new Label(false, previousVertexId, rc, latest, load, completed, open,
                ngCrit, visits, path, durationResourceActive,
                suffixTransitTime, suffixReadyFloor);
    }
}
