package pdp.data;

/**
 * A pickup-and-delivery request.
 * Each request r consists of a pickup node (r+) and a delivery node (r-),
 * with a load q_r > 0 that must be transported from pickup to delivery.
 */
public class Request {
    private final int id;
    private final Node pickup;     // r+ (pickup node)
    private final Node delivery;   // r- (delivery node)
    private final double load;     // Quantity to transport (q_r)

    public Request(int id, Node pickup, Node delivery, double load) {
        this.id = id;
        this.pickup = pickup;
        this.delivery = delivery;
        this.load = load;
    }

    public int getId() {
        return id;
    }
    public Node getPickup() {
        return pickup;
    }
    public Node getDelivery() {
        return delivery;
    }
    public double getLoad() {
        return load;
    }

    @Override
    public String toString() {
        return String.format("Request[%d] pickup=%d delivery=%d load=%.1f",
                id, pickup.getId(), delivery.getId(), load);
    }
}
