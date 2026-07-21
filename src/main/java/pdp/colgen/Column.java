package pdp.colgen;

import pdp.cuts.SubsetRowCut;
import pdp.data.PDPTWInstance;

import java.util.*;

/**
 * A column in the master problem, representing a vehicle route.
 * Each column corresponds to a feasible PDPTW route.
 *
 * Extended to support:
 * - Subset-Row cut coefficients (Section 4.2)
 * - Handling of NG-route feasibility (Section 4.1)
 */
public class Column {
    private final int id;                    // Column ID
    private final int[] nodeSequence;        // Node indices in order
    private final double cost;               // Route cost (travel distance)
    private final double reducedCost;        // Reduced cost at current dual prices

    // Artificial column flag and fleet coefficient (Section: RMP feasibility).
    // A real route consumes one vehicle (fleetCoefficient = 1); an artificial
    // column (used only to keep the RMP feasible at start) consumes none (0).
    private final boolean artificial;
    private final double fleetCoefficient;

    // Served request IDs (precomputed for efficiency)
    private final Set<Integer> servedRequests;
    private final int[] servedRequestArray;

    // SR cut coefficients for each active cut
    private double[] srCutCoefficients;

    public Column(int id, int[] nodeSequence, double cost, double reducedCost, PDPTWInstance instance) {
        this(id, nodeSequence, cost, reducedCost, instance, false, 1.0);
    }

    /**
     * Artificial column: covers exactly one request, carries a huge penalty so
     * the pricing subproblem immediately drives it out of the basis, and does
     * not consume a vehicle (fleet coefficient 0).  Used to guarantee an initial
     * RMP feasible solution even when the fleet limit is smaller than the number
     * of requests (matching the reference implementation).
     */
    public Column(int id, int requestId, double penalty, PDPTWInstance instance) {
        this.id = id;
        this.nodeSequence = new int[]{instance.getStartDepotIndex(), instance.getEndDepotIndex()};
        this.cost = penalty;
        this.reducedCost = penalty;
        this.artificial = true;
        this.fleetCoefficient = 0.0;
        this.servedRequests = new HashSet<>();
        this.servedRequests.add(requestId);
        this.servedRequestArray = new int[]{requestId};
        this.srCutCoefficients = new double[0];
    }

    private Column(int id, int[] nodeSequence, double cost, double reducedCost,
                   PDPTWInstance instance, boolean artificial, double fleetCoefficient) {
        this.id = id;
        this.nodeSequence = nodeSequence.clone();
        this.cost = cost;
        this.reducedCost = reducedCost;
        this.artificial = artificial;
        this.fleetCoefficient = fleetCoefficient;
        this.servedRequests = new HashSet<>();
        if (instance != null) {
            int lastNodeIndex = instance.getNumNodes() - 1;
            for (int node : nodeSequence) {
                if (node > 0 && node < lastNodeIndex) {
                    int reqId = instance.getRequestId(node);
                    if (reqId >= 0) servedRequests.add(reqId);
                }
            }
        }
        this.servedRequestArray = servedRequests.stream().mapToInt(Integer::intValue).toArray();
    }

    // === Getters ===

    public int getId() { return id; }
    public int[] getNodeSequence() { return nodeSequence; }
    public double getCost() { return cost; }
    public double getReducedCost() { return reducedCost; }
    public Set<Integer> getServedRequests() { return servedRequests; }
    public boolean isArtificial() { return artificial; }
    public double getFleetCoefficient() { return fleetCoefficient; }

    public List<Integer> getServedCustomers() {
        List<Integer> customers = new ArrayList<>();
        for (int node : nodeSequence) {
            if (node > 0 && node < nodeSequence.length - 1) {
                customers.add(node);
            }
        }
        return customers;
    }

    public Set<Integer> getServedRequests(int numRequests) {
        return servedRequests;
    }

    public int[] getServedRequestArray() { return servedRequestArray; }

    /**
     * Precompute SR cut coefficients for this column.
     */
    public void computeSRCutCoefficients(List<SubsetRowCut> cuts) {
        this.srCutCoefficients = new double[cuts.size()];
        for (int i = 0; i < cuts.size(); i++) {
            srCutCoefficients[i] = cuts.get(i).getCoefficient(servedRequests);
        }
    }

    public double[] getSRCutCoefficients() {
        return srCutCoefficients;
    }

    /**
     * Get the SR cut coefficient for a specific cut index.
     */
    public double getSRCutCoefficient(int cutIndex) {
        if (srCutCoefficients == null || cutIndex >= srCutCoefficients.length) return 0.0;
        return srCutCoefficients[cutIndex];
    }

    @Override
    public String toString() {
        return String.format("Column[%d] cost=%.2f redCost=%.2f nodes=%s",
                id, cost, reducedCost, Arrays.toString(nodeSequence));
    }
}
