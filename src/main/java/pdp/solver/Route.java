package pdp.solver;

import java.util.*;

/**
 * A vehicle route in a PDPTW solution.
 * Contains the sequence of nodes visited by a single vehicle.
 */
public class Route {
    private final int vehicleId;
    private final List<Integer> nodeSequence;
    private final double cost;
    private final double load;

    public Route(int vehicleId, List<Integer> nodeSequence, double cost, double load) {
        this.vehicleId = vehicleId;
        this.nodeSequence = new ArrayList<>(nodeSequence);
        this.cost = cost;
        this.load = load;
    }

    public int getVehicleId() { return vehicleId; }
    public List<Integer> getNodeSequence() { return nodeSequence; }
    public double getCost() { return cost; }
    public double getLoad() { return load; }

    public int getNumberOfStops() { return nodeSequence.size() - 2; } // excluding depots

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("Route[V%d] cost=%.2f load=%.1f nodes=[", vehicleId, cost, load));
        for (int i = 0; i < nodeSequence.size(); i++) {
            if (i > 0) sb.append(" -> ");
            sb.append(nodeSequence.get(i));
        }
        sb.append("]");
        return sb.toString();
    }
}
