package pdp.data;

/**
 * Represents a node in the PDPTW network.
 * Nodes can be: depot (start/end), pickup, or delivery.
 */
public class Node {
    public enum NodeType { DEPOT, PICKUP, DELIVERY }

    private final int id;              // Unique node ID
    private final int requestId;       // Request ID (-1 for depot)
    private final NodeType type;
    private final double x;            // x-coordinate
    private final double y;            // y-coordinate
    private final double readyTime;    // Earliest time (a_i)
    private final double dueTime;      // Latest time (b_i)
    private final double serviceTime;  // Service duration (s_i)
    private final double load;         // Load change (q_i)

    public Node(int id, int requestId, NodeType type,
                double x, double y, double readyTime, double dueTime,
                double serviceTime, double load) {
        this.id = id;
        this.requestId = requestId;
        this.type = type;
        this.x = x;
        this.y = y;
        this.readyTime = readyTime;
        this.dueTime = dueTime;
        this.serviceTime = serviceTime;
        this.load = load;
    }

    /** Distance from this node to another (Euclidean). */
    public double distanceTo(Node other) {
        double dx = this.x - other.x;
        double dy = this.y - other.y;
        return Math.sqrt(dx * dx + dy * dy);
    }

    // === Getters ===

    public int getId() { return id; }
    public int getRequestId() { return requestId; }
    public NodeType getType() { return type; }
    public double getX() { return x; }
    public double getY() { return y; }
    public double getReadyTime() { return readyTime; }
    public double getDueTime() { return dueTime; }
    public double getServiceTime() { return serviceTime; }
    public double getLoad() { return load; }

    public boolean isDepot() { return type == NodeType.DEPOT; }
    public boolean isPickup() { return type == NodeType.PICKUP; }
    public boolean isDelivery() { return type == NodeType.DELIVERY; }

    @Override
    public String toString() {
        return String.format("Node[%d] %s req=%d [%.1f,%.1f] load=%.1f",
                id, type, requestId, readyTime, dueTime, load);
    }
}
