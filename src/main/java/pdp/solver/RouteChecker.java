package pdp.solver;

import pdp.data.Node;
import pdp.data.PDPTWInstance;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Validates feasibility of a single PDPTW route (node index sequence).
 */
public final class RouteChecker {

    private static final double EPS = 1e-6;

    private RouteChecker() {}

    /**
     * Check whether a route is feasible w.r.t. capacity, time windows,
     * pickup-before-delivery, depot endpoints, and optional max route duration.
     */
    public static boolean isRouteFeasible(PDPTWInstance instance, List<Integer> path) {
        if (path == null || path.size() < 2) return false;

        int start = instance.getStartDepotIndex();
        int end = instance.getEndDepotIndex();
        if (path.get(0) != start || path.get(path.size() - 1) != end) return false;

        double time = instance.getNode(start).getReadyTime();
        double load = 0.0;
        double routeStartTime = time;
        Map<Integer, Integer> pickupPos = new HashMap<>();

        for (int i = 1; i < path.size(); i++) {
            int prev = path.get(i - 1);
            int curr = path.get(i);
            Node prevNode = instance.getNode(prev);
            Node currNode = instance.getNode(curr);

            time = Math.max(time, prevNode.getReadyTime()) + prevNode.getServiceTime()
                    + instance.getTravelTime(prev, curr);
            if (time > currNode.getDueTime() + EPS) return false;

            time = Math.max(time, currNode.getReadyTime());

            if (currNode.isPickup()) {
                pickupPos.put(currNode.getRequestId(), i);
            } else if (currNode.isDelivery()) {
                Integer pPos = pickupPos.get(currNode.getRequestId());
                if (pPos == null || pPos >= i) return false;
            }

            load += currNode.getLoad();
            if (load < -EPS || load > instance.getVehicleCapacity() + EPS) return false;
        }

        double maxDuration = instance.getMaxRouteDuration();
        if (maxDuration > EPS && time - routeStartTime > maxDuration + EPS) {
            return false;
        }
        return true;
    }
}
