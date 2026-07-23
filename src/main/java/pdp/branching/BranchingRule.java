package pdp.branching;

import pdp.data.PDPTWInstance;

import java.util.*;

/**
 * Represents a branching decision in the Branch-and-Price tree.
 *
 * The paper-compatible path uses vehicle-count and vertex-subset outflow rows.
 * Legacy arc/precedence values remain readable for old experiments, but are not
 * selected by the paper-compatible branch selector.
 */
public class BranchingRule {

    public enum BranchType {
        /** Branch on total vehicle count: Σ θ_k ≤ floor(val) or ≥ ceil(val) */
        VEHICLE_COUNT,
        /** Branch on x(delta+(S)) for a vertex subset S. */
        SET_OUTFLOW,
        /** Branch on arc / pairwise precedence */
        ARC_FORBID,
        /** Branch on arc / pairwise precedence - force arc */
        ARC_FORCE,
        /** Branch on which of two requests is served first */
        PRECEDENCE
    }

    private final int branchNodeId;
    private final BranchType type;

    // For VEHICLE_COUNT
    private final double vehicleThreshold;

    // For ARC/PRECEDENCE
    private final int nodeA;
    private final int nodeB;
    private final int requestA;
    private final int requestB;

    // For SET_OUTFLOW. The value is copied on construction and never exposed
    // as a mutable internal object.
    private final BitSet vertexSet;
    private final double rowRhs;

    // Whether this is the "left" (down) or "right" (up) branch
    private final boolean isLeftBranch;

    // Depth in B&B tree
    private final int depth;

    // Parent branching rule that led to this node
    private final BranchingRule parent;

    public BranchingRule(int branchNodeId, BranchType type, boolean isLeftBranch, int depth,
                         double vehicleThreshold, int nodeA, int nodeB,
                         int requestA, int requestB, BranchingRule parent) {
        this(branchNodeId, type, isLeftBranch, depth, vehicleThreshold,
                nodeA, nodeB, requestA, requestB, null, vehicleThreshold, parent);
    }

    private BranchingRule(int branchNodeId, BranchType type, boolean isLeftBranch, int depth,
                          double vehicleThreshold, int nodeA, int nodeB,
                          int requestA, int requestB, BitSet vertexSet,
                          double rowRhs, BranchingRule parent) {
        this.branchNodeId = branchNodeId;
        this.type = type;
        this.isLeftBranch = isLeftBranch;
        this.depth = depth;
        this.vehicleThreshold = vehicleThreshold;
        this.nodeA = nodeA;
        this.nodeB = nodeB;
        this.requestA = requestA;
        this.requestB = requestB;
        this.vertexSet = vertexSet == null ? null : (BitSet) vertexSet.clone();
        this.rowRhs = rowRhs;
        this.parent = parent;
    }

    // === Factory methods ===

    public static BranchingRule createVehicleCountDown(int nodeId, double threshold, int depth, BranchingRule parent) {
        double rhs = Math.floor(threshold);
        return new BranchingRule(nodeId, BranchType.VEHICLE_COUNT, true, depth,
                rhs, -1, -1, -1, -1, null, rhs, parent);
    }

    public static BranchingRule createVehicleCountUp(int nodeId, double threshold, int depth, BranchingRule parent) {
        double rhs = Math.ceil(threshold);
        return new BranchingRule(nodeId, BranchType.VEHICLE_COUNT, false, depth,
                rhs, -1, -1, -1, -1, null, rhs, parent);
    }

    public static BranchingRule createSetOutflowDown(int nodeId, BitSet set,
                                                      double value, int depth,
                                                      BranchingRule parent) {
        Objects.requireNonNull(set, "set");
        return new BranchingRule(nodeId, BranchType.SET_OUTFLOW, true, depth,
                -1.0, -1, -1, -1, -1, set, Math.floor(value), parent);
    }

    public static BranchingRule createSetOutflowUp(int nodeId, BitSet set,
                                                    double value, int depth,
                                                    BranchingRule parent) {
        Objects.requireNonNull(set, "set");
        return new BranchingRule(nodeId, BranchType.SET_OUTFLOW, false, depth,
                -1.0, -1, -1, -1, -1, set, Math.ceil(value), parent);
    }

    public static BranchingRule createArcForbid(int nodeId, int nodeA, int nodeB, int depth, BranchingRule parent) {
        return new BranchingRule(nodeId, BranchType.ARC_FORBID, true, depth,
                -1, nodeA, nodeB, -1, -1, parent);
    }

    public static BranchingRule createArcForce(int nodeId, int nodeA, int nodeB, int depth, BranchingRule parent) {
        return new BranchingRule(nodeId, BranchType.ARC_FORCE, false, depth,
                -1, nodeA, nodeB, -1, -1, parent);
    }

    public static BranchingRule createPrecedence(int nodeId, int reqA, int reqB,
                                                  boolean aBeforeB, int depth, BranchingRule parent) {
        return new BranchingRule(nodeId, BranchType.PRECEDENCE, aBeforeB, depth,
                -1, -1, -1, reqA, reqB, parent);
    }

    // === Getters ===

    public int getBranchNodeId() { return branchNodeId; }
    public BranchType getType() { return type; }
    public boolean isLeftBranch() { return isLeftBranch; }
    public int getDepth() { return depth; }
    public double getVehicleThreshold() { return vehicleThreshold; }
    public int getNodeA() { return nodeA; }
    public int getNodeB() { return nodeB; }
    public int getRequestA() { return requestA; }
    public int getRequestB() { return requestB; }
    public BitSet getVertexSet() {
        return vertexSet == null ? null : (BitSet) vertexSet.clone();
    }
    public double getRowRhs() { return rowRhs; }
    public boolean hasParent() { return parent != null; }
    public BranchingRule getParent() { return parent; }

    /** True when the branch row can be represented as additive arc costs. */
    public boolean supportsPricingDual() {
        return type == BranchType.VEHICLE_COUNT
                || type == BranchType.SET_OUTFLOW
                || type == BranchType.ARC_FORBID
                || type == BranchType.ARC_FORCE;
    }

    /** Coefficient of a directed arc in this branch row. */
    public double getArcCoefficient(int from, int to, PDPTWInstance instance) {
        switch (type) {
            case VEHICLE_COUNT:
                return from == instance.getStartDepotIndex()
                        ? 1.0 : 0.0;
            case SET_OUTFLOW:
                return vertexSet != null && vertexSet.get(from) && !vertexSet.get(to)
                        ? 1.0 : 0.0;
            case ARC_FORBID:
            case ARC_FORCE:
                return from == nodeA && to == nodeB ? 1.0 : 0.0;
            default:
                return 0.0;
        }
    }

    /** Coefficient of a complete route in this branch row. */
    public double getRouteCoefficient(int[] nodeSequence, PDPTWInstance instance) {
        if (nodeSequence == null) return 0.0;
        if (type == BranchType.VEHICLE_COUNT) {
            return nodeSequence.length >= 2 ? 1.0 : 0.0;
        }
        double value = 0.0;
        for (int i = 1; i < nodeSequence.length; i++) {
            value += getArcCoefficient(nodeSequence[i - 1], nodeSequence[i], instance);
        }
        return value;
    }

    /**
     * Check if a given route (column) satisfies this branching rule.
     */
    public boolean isSatisfiedBy(int[] nodeSequence) {
        switch (type) {
            case VEHICLE_COUNT:
                return true; // checked at master problem level
            case SET_OUTFLOW:
                return true; // global row, not a per-route filter
            case ARC_FORBID:
                for (int i = 1; i < nodeSequence.length; i++) {
                    if (nodeSequence[i - 1] == nodeA && nodeSequence[i] == nodeB) {
                        return false;
                    }
                }
                return true;
            case ARC_FORCE:
                for (int i = 1; i < nodeSequence.length; i++) {
                    if (nodeSequence[i - 1] == nodeA && nodeSequence[i] == nodeB) {
                        return true;
                    }
                }
                return false;
            case PRECEDENCE:
                // Find pickup positions of requestA and requestB
                int posA = -1, posB = -1;
                for (int i = 0; i < nodeSequence.length; i++) {
                    int val = nodeSequence[i];
                    // Pickup of request r is at index 1 + 2*r in PDPTWInstance
                    if (val == 1 + 2 * requestA) posA = i;
                    if (val == 1 + 2 * requestB) posB = i;
                }
                if (posA < 0 || posB < 0) return true; // column may serve subset
                return isLeftBranch() ? (posA < posB) : (posB < posA);
            default:
                return true;
        }
    }

    /**
     * Get a description of this branching rule.
     */
    public String getDescription() {
        StringBuilder sb = new StringBuilder();
        sb.append("Branch[");
        if (parent != null) sb.append("depth=").append(depth).append(" ");
        switch (type) {
            case VEHICLE_COUNT:
                sb.append("Vehicles ")
                        .append(isLeftBranch ? "≤" : "≥")
                        .append(" ").append(formatRhs(rowRhs));
                break;
            case SET_OUTFLOW:
                sb.append("x(delta+(S)) ")
                        .append(isLeftBranch ? "≤" : "≥")
                        .append(" ").append(formatRhs(rowRhs))
                        .append(" S=").append(vertexSet);
                break;
            case ARC_FORBID:
                sb.append("Forbid arc ").append(nodeA).append("->").append(nodeB);
                break;
            case ARC_FORCE:
                sb.append("Force arc ").append(nodeA).append("->").append(nodeB);
                break;
            case PRECEDENCE:
                sb.append("Request ").append(requestA)
                        .append(isLeftBranch ? " before " : " after ")
                        .append(requestB);
                break;
        }
        sb.append("]");
        return sb.toString();
    }

    private static String formatRhs(double value) {
        return Math.rint(value) == value
                ? Integer.toString((int) value)
                : String.format(Locale.ROOT, "%.6f", value);
    }

    @Override
    public String toString() { return getDescription(); }
}
