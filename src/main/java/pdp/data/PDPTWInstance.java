package pdp.data;

import java.util.*;
import java.io.*;
import java.nio.file.*;

/**
 * PDPTW instance data: depot, requests, and vehicle capacity.
 * Based on the standard Li & Lim benchmark format.
 */
public class PDPTWInstance {
    public static final double RC_PLUS_DUE_EXTENSION = 25.0;
    public static final double RC_PLUS_CAPACITY_EXTENSION = 10.0;

    private enum MaxRouteDurationOrigin {
        EXPLICIT,
        START_DEPOT_HORIZON
    }

    private final String name;
    private final Node startDepot;          // Start depot (source)
    private final Node endDepot;            // End depot (sink)
    private final List<Request> requests;
    private final double vehicleCapacity;   // Q
    private final double maxRouteDuration;  // Maximum route duration (optional)
    private final int numVehicles;          // Available vehicles
    private final double vehicleFixedCost;  // Charged once for every non-empty route
    private final boolean rcPlusDerived;
    private final MaxRouteDurationOrigin maxRouteDurationOrigin;

    // Convenience: all nodes (0 = startDepot, ... , N-1 = endDepot)
    private final List<Node> allNodes;
    // Precomputed travel time matrix (Euclidean distance)
    private final double[][] travelTimes;
    // For each node, whether we can travel from i to j
    private final boolean[][] feasibleArc;

    public PDPTWInstance(String name, Node startDepot, Node endDepot,
                         List<Request> requests, double vehicleCapacity,
                         double maxRouteDuration, int numVehicles) {
        this(name, startDepot, endDepot, requests, vehicleCapacity,
                maxRouteDuration, numVehicles, 0.0);
    }

    public PDPTWInstance(String name, Node startDepot, Node endDepot,
                         List<Request> requests, double vehicleCapacity,
                         double maxRouteDuration, int numVehicles,
                         double vehicleFixedCost) {
        this(name, startDepot, endDepot, requests, vehicleCapacity,
                maxRouteDuration, numVehicles, vehicleFixedCost, false,
                MaxRouteDurationOrigin.EXPLICIT);
    }

    private PDPTWInstance(String name, Node startDepot, Node endDepot,
                          List<Request> requests, double vehicleCapacity,
                          double maxRouteDuration, int numVehicles,
                          double vehicleFixedCost, boolean rcPlusDerived,
                          MaxRouteDurationOrigin maxRouteDurationOrigin) {
        this.name = name;
        this.startDepot = startDepot;
        this.endDepot = endDepot;
        this.requests = List.copyOf(requests);
        this.vehicleCapacity = vehicleCapacity;
        this.maxRouteDuration = maxRouteDuration;
        this.numVehicles = numVehicles;
        this.vehicleFixedCost = vehicleFixedCost;
        this.rcPlusDerived = rcPlusDerived;
        this.maxRouteDurationOrigin = maxRouteDurationOrigin;

        // Build allNodes list: [startDepot, pickup1, delivery1, pickup2, delivery2, ..., endDepot]
        List<Node> nodes = new ArrayList<>();
        nodes.add(startDepot);
        for (Request req : requests) {
            nodes.add(req.getPickup());
            nodes.add(req.getDelivery());
        }
        nodes.add(endDepot);
        this.allNodes = List.copyOf(nodes);

        int n = allNodes.size();
        this.travelTimes = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                travelTimes[i][j] = allNodes.get(i).distanceTo(allNodes.get(j));
            }
        }

        // Compute feasible arcs based on time windows
        this.feasibleArc = new boolean[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                if (i == j) {
                    feasibleArc[i][j] = false;
                    continue;
                }
                Node ni = allNodes.get(i);
                Node nj = allNodes.get(j);
                // A delivery cannot precede its pickup
                if (nj.isPickup() && ni.getRequestId() == nj.getRequestId()) {
                    feasibleArc[i][j] = false;
                    continue;
                }
                // Basic time window feasibility
                double earliestArrival = ni.getReadyTime() + ni.getServiceTime() + travelTimes[i][j];
                feasibleArc[i][j] = earliestArrival <= nj.getDueTime() + 1e-6;
            }
        }
    }

    /**
     * Build an instance whose route-duration limit is defined by the start-depot horizon.
     * File loaders should use this factory so later data derivations preserve that origin.
     */
    public static PDPTWInstance createWithDepotHorizonDuration(
            String name, Node startDepot, Node endDepot, List<Request> requests,
            double vehicleCapacity, int numVehicles, double vehicleFixedCost) {
        double maxRouteDuration = startDepot.getDueTime() - startDepot.getReadyTime();
        return new PDPTWInstance(name, startDepot, endDepot, requests,
                vehicleCapacity, maxRouteDuration, numVehicles, vehicleFixedCost,
                false, MaxRouteDurationOrigin.START_DEPOT_HORIZON);
    }

    // === Getters ===

    public String getName() { return name; }
    public Node getStartDepot() { return startDepot; }
    public Node getEndDepot() { return endDepot; }
    public List<Request> getRequests() { return requests; }
    public double getVehicleCapacity() { return vehicleCapacity; }
    public double getMaxRouteDuration() { return maxRouteDuration; }
    public int getNumVehicles() { return numVehicles; }
    public double getVehicleFixedCost() { return vehicleFixedCost; }
    public boolean isRcPlusDerived() { return rcPlusDerived; }
    public int getNumRequests() { return requests.size(); }
    public List<Node> getAllNodes() { return allNodes; }
    public int getNumNodes() { return allNodes.size(); }
    public double getTravelTime(int i, int j) { return travelTimes[i][j]; }
    public boolean isFeasibleArc(int i, int j) { return feasibleArc[i][j]; }
    public double[][] getTravelTimes() { return travelTimes; }

    /** Index of start depot (always 0). */
    public int getStartDepotIndex() { return 0; }

    /** Index of end depot (always last). */
    public int getEndDepotIndex() { return allNodes.size() - 1; }

    /** Get node by index. */
    public Node getNode(int index) { return allNodes.get(index); }

    /** Find index of a pickup node for a given request. */
    public int getPickupIndex(int requestId) {
        return 1 + requestId * 2;
    }

    /** Find index of a delivery node for a given request. */
    public int getDeliveryIndex(int requestId) {
        return 1 + requestId * 2 + 1;
    }

    /** Get request ID from a node index (-1 for depot). */
    public int getRequestId(int nodeIndex) {
        return allNodes.get(nodeIndex).getRequestId();
    }

    /** Check if node is a pickup in the allNodes list. */
    public boolean isPickup(int nodeIndex) {
        return allNodes.get(nodeIndex).isPickup();
    }

    /** Check if node is a delivery in the allNodes list. */
    public boolean isDelivery(int nodeIndex) {
        return allNodes.get(nodeIndex).isDelivery();
    }

    public PDPTWInstance withVehicleFixedCost(double fixedCost) {
        if (Double.compare(vehicleFixedCost, fixedCost) == 0) return this;
        return new PDPTWInstance(name, startDepot, endDepot, requests,
                vehicleCapacity, maxRouteDuration, numVehicles, fixedCost, rcPlusDerived,
                maxRouteDurationOrigin);
    }

    /**
     * Derive the paper's RC+ data from an RC instance without mutating the source.
     * Every time-window upper bound increases by 25 and vehicle capacity by 10.
     */
    public PDPTWInstance withRcPlusData() {
        if (rcPlusDerived) return this;

        Node derivedStart = copyWithDueTime(
                startDepot, startDepot.getDueTime() + RC_PLUS_DUE_EXTENSION);
        Node derivedEnd = copyWithDueTime(
                endDepot, endDepot.getDueTime() + RC_PLUS_DUE_EXTENSION);
        List<Request> derivedRequests = new ArrayList<>(requests.size());
        for (Request request : requests) {
            Node pickup = copyWithDueTime(
                    request.getPickup(),
                    request.getPickup().getDueTime() + RC_PLUS_DUE_EXTENSION);
            Node delivery = copyWithDueTime(
                    request.getDelivery(),
                    request.getDelivery().getDueTime() + RC_PLUS_DUE_EXTENSION);
            derivedRequests.add(new Request(
                    request.getId(), pickup, delivery, request.getLoad()));
        }

        double derivedMaxDuration = maxRouteDurationOrigin
                == MaxRouteDurationOrigin.START_DEPOT_HORIZON
                ? maxRouteDuration + RC_PLUS_DUE_EXTENSION : maxRouteDuration;
        return new PDPTWInstance(name, derivedStart, derivedEnd, derivedRequests,
                vehicleCapacity + RC_PLUS_CAPACITY_EXTENSION,
                derivedMaxDuration, numVehicles, vehicleFixedCost, true,
                maxRouteDurationOrigin);
    }

    private static Node copyWithDueTime(Node node, double dueTime) {
        return new Node(node.getId(), node.getRequestId(), node.getType(),
                node.getX(), node.getY(), node.getReadyTime(), dueTime,
                node.getServiceTime(), node.getLoad());
    }

    /**
     * Load a PDPTW instance from a Li & Lim format file.
     */
    public static PDPTWInstance loadFromFile(String filePath) throws IOException {
        List<String> lines = Files.readAllLines(Paths.get(filePath));
        List<String> dataLines = new ArrayList<>();
        boolean headerDone = false;

        for (String line : lines) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("//") || line.startsWith("#")) continue;
            if (!headerDone && line.matches(".*\\d+.*")) {
                // Check if it's the header line
                String[] parts = line.split("\\s+");
                if (parts.length >= 3 && line.contains("CUSTOMER")) continue;
                headerDone = true;
            }
            if (headerDone) {
                dataLines.add(line);
            }
        }

        if (dataLines.size() < 2) {
            throw new IOException("Invalid instance file: not enough data lines");
        }

        // First data line: vehicle info
        String[] firstParts = dataLines.get(0).split("\\s+");
        int vehicleNumber = Integer.parseInt(firstParts[0]);
        double capacity = Double.parseDouble(firstParts[1]);

        // Parse customer data
        List<Node> pickupNodes = new ArrayList<>();
        Map<Integer, Node> deliveryMap = new HashMap<>();
        List<String[]> deliveryLines = new ArrayList<>();
        List<Double> loads = new ArrayList<>();
        Map<Integer, Integer> pickupNoToIndex = new HashMap<>();
        Node startDepot = null;
        Node endDepot = null;

        int lineIdx = 1;
        while (lineIdx < dataLines.size()) {
            String[] parts = dataLines.get(lineIdx).split("\\s+");
            if (parts.length < 9) {
                lineIdx++;
                continue;
            }
            int custNo = Integer.parseInt(parts[0]);
            double x = Double.parseDouble(parts[1]);
            double y = Double.parseDouble(parts[2]);
            double demand = Double.parseDouble(parts[3]);
            double ready = Double.parseDouble(parts[4]);
            double due = Double.parseDouble(parts[5]);
            double service = Double.parseDouble(parts[6]);
            int pickupOf = Integer.parseInt(parts[7]);  // for delivery: the pickup it pairs with

            if (custNo == 0) {
                // Depot
                startDepot = new Node(0, -1, Node.NodeType.DEPOT, x, y, ready, due, service, 0);
                endDepot = new Node(1, -1, Node.NodeType.DEPOT, x, y, ready, due, service, 0);
            } else if (pickupOf == 0) {
                // Pickup node
                int idx = pickupNodes.size();
                Node pNode = new Node(custNo, idx, Node.NodeType.PICKUP,
                        x, y, ready, due, service, demand);
                pickupNoToIndex.put(custNo, idx);
                pickupNodes.add(pNode);
                loads.add(demand);
            } else {
                // Delivery node: store raw parts to process after pickups parsed
                deliveryLines.add(parts);
            }
            lineIdx++;
        }

        if (startDepot == null) {
            throw new IOException("No depot found in instance file");
        }

        // Process stored delivery lines and assign to correct request indices
        for (String[] parts : deliveryLines) {
            int custNo = Integer.parseInt(parts[0]);
            double x = Double.parseDouble(parts[1]);
            double y = Double.parseDouble(parts[2]);
            double demand = Double.parseDouble(parts[3]);
            double ready = Double.parseDouble(parts[4]);
            double due = Double.parseDouble(parts[5]);
            double service = Double.parseDouble(parts[6]);
            int pickupOf = Integer.parseInt(parts[7]);
            Integer reqIdx = pickupNoToIndex.get(pickupOf);
            int reqId = reqIdx != null ? reqIdx : (pickupOf - 1);
            Node dNode = new Node(custNo, reqId, Node.NodeType.DELIVERY,
                    x, y, ready, due, service, demand);
            deliveryMap.put(reqId, dNode);
        }

        List<Request> requests = new ArrayList<>();
        for (int i = 0; i < pickupNodes.size(); i++) {
            Node pu = pickupNodes.get(i);
            Node de = deliveryMap.get(i);
            if (de == null) {
                throw new IOException("Missing delivery for pickup index " + i);
            }
            requests.add(new Request(i, pu, de, loads.get(i)));
        }

        return createWithDepotHorizonDuration(new File(filePath).getName(),
                startDepot, endDepot, requests, capacity, vehicleNumber, 0.0);
    }

    @Override
    public String toString() {
        return String.format("PDPTW[%s] %d requests, cap=%.1f, %d vehicles, %d nodes",
                name, requests.size(), vehicleCapacity, numVehicles, allNodes.size());
    }
}
