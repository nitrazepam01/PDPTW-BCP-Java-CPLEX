package pdp.branching;

import pdp.data.PDPTWInstance;

import java.util.*;

/**
 * Represents a branching decision in the Branch-and-Price tree.
 *
 * Two types of branching are used (Section 5 of Gschwind et al. 2018):
 * 1. Branching on the number of vehicles: sum of θ_k ≷ threshold
 * 2. Branching on an arc (a,b): force or forbid arc (a,b) in the solution
 *
 * Ryan-Foster branching for PDPTW:
 * Instead of branching on individual arcs (which can be problematic for
 * multiple depots/compatibility), we branch on pairwise precedence:
 * given two requests r and s, we branch on whether r is served before s
 * or s before r. This is equivalent to branching on the arc ordering.
 */
public class BranchingRule {

    public enum BranchType {
        /** Branch on total vehicle count: Σ θ_k ≤ floor(val) or ≥ ceil(val) */
        VEHICLE_COUNT,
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

    // Whether this is the "left" (down) or "right" (up) branch
    private final boolean isLeftBranch;

    // Depth in B&B tree
    private final int depth;

    // Parent branching rule that led to this node
    private final BranchingRule parent;

    public BranchingRule(int branchNodeId, BranchType type, boolean isLeftBranch, int depth,
                         double vehicleThreshold, int nodeA, int nodeB,
                         int requestA, int requestB, BranchingRule parent) {
        this.branchNodeId = branchNodeId;
        this.type = type;
        this.isLeftBranch = isLeftBranch;
        this.depth = depth;
        this.vehicleThreshold = vehicleThreshold;
        this.nodeA = nodeA;
        this.nodeB = nodeB;
        this.requestA = requestA;
        this.requestB = requestB;
        this.parent = parent;
    }

    // === Factory methods ===

    public static BranchingRule createVehicleCountDown(int nodeId, double threshold, int depth, BranchingRule parent) {
        return new BranchingRule(nodeId, BranchType.VEHICLE_COUNT, true, depth,
                Math.floor(threshold), -1, -1, -1, -1, parent);
    }

    public static BranchingRule createVehicleCountUp(int nodeId, double threshold, int depth, BranchingRule parent) {
        return new BranchingRule(nodeId, BranchType.VEHICLE_COUNT, false, depth,
                Math.ceil(threshold), -1, -1, -1, -1, parent);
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
    public boolean hasParent() { return parent != null; }
    public BranchingRule getParent() { return parent; }

    /**
     * Check if a given route (column) satisfies this branching rule.
     */
    public boolean isSatisfiedBy(int[] nodeSequence) {
        switch (type) {
            case VEHICLE_COUNT:
                return true; // checked at master problem level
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
                        .append(" ").append((int) vehicleThreshold);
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

    @Override
    public String toString() { return getDescription(); }
}
