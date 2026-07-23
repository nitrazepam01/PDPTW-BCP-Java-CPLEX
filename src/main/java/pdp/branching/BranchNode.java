package pdp.branching;

import pdp.colgen.Column;
import pdp.data.PDPTWInstance;

import java.util.*;

/**
 * A node in the Branch-and-Bound / Branch-and-Price tree.
 * Each node represents a restricted version of the original problem
 * with additional branching constraints.
 */
public class BranchNode {

    private final int nodeId;
    private final int depth;
    private final BranchNode parent;
    private final List<BranchingRule> branchingRules;

    // Statistics
    private double lpObjective;
    private double bestIntegerObjective;
    private boolean explored;
    private boolean prunedByBound;
    private boolean prunedByInfeasibility;
    private long depthFirstPriority;

    // The LP solution at this node
    private double[] solution;

    // Generated columns (warm start for child nodes)
    private List<Column> columns;

    // Which child nodes have been created
    private BranchNode leftChild;
    private BranchNode rightChild;

    public BranchNode(int nodeId, int depth, BranchNode parent) {
        this.nodeId = nodeId;
        this.depth = depth;
        this.parent = parent;
        this.branchingRules = new ArrayList<>();
        this.explored = false;
        this.prunedByBound = false;
        this.prunedByInfeasibility = false;
        this.lpObjective = Double.MAX_VALUE;
        this.bestIntegerObjective = Double.MAX_VALUE;
        this.depthFirstPriority = 0L;
        this.columns = new ArrayList<>();

        // Inherit branching rules from parent
        if (parent != null) {
            this.branchingRules.addAll(parent.getBranchingRules());
            this.columns = new ArrayList<>(parent.getColumns());
        }
    }

    public void addBranchingRule(BranchingRule rule) {
        branchingRules.add(rule);
    }

    // === Getters/Setters ===

    public int getNodeId() { return nodeId; }
    public int getDepth() { return depth; }
    public BranchNode getParent() { return parent; }
    public List<BranchingRule> getBranchingRules() {
        return Collections.unmodifiableList(branchingRules);
    }

    public double getLpObjective() { return lpObjective; }
    public void setLpObjective(double val) { this.lpObjective = val; }

    public double getBestIntegerObjective() { return bestIntegerObjective; }
    public void setBestIntegerObjective(double val) { this.bestIntegerObjective = val; }

    public boolean isExplored() { return explored; }
    public void setExplored(boolean val) { this.explored = val; }

    public boolean isPrunedByBound() { return prunedByBound; }
    public void setPrunedByBound(boolean val) { this.prunedByBound = val; }

    public boolean isPrunedByInfeasibility() { return prunedByInfeasibility; }
    public void setPrunedByInfeasibility(boolean val) { this.prunedByInfeasibility = val; }

    public long getDepthFirstPriority() { return depthFirstPriority; }
    public void setDepthFirstPriority(long priority) { this.depthFirstPriority = priority; }

    public double[] getSolution() { return solution; }
    public void setSolution(double[] sol) { this.solution = sol; }

    public List<Column> getColumns() { return columns; }
    public void setColumns(List<Column> cols) { this.columns = new ArrayList<>(cols); }

    public BranchNode getLeftChild() { return leftChild; }
    public void setLeftChild(BranchNode node) { this.leftChild = node; }

    public BranchNode getRightChild() { return rightChild; }
    public void setRightChild(BranchNode node) { this.rightChild = node; }

    public boolean isLeaf() { return leftChild == null && rightChild == null; }

    /**
     * Check if this node has been fully processed.
     */
    public boolean isProcessed() {
        return explored || prunedByBound || prunedByInfeasibility;
    }

    @Override
    public String toString() {
        return String.format("BranchNode[%d] depth=%d LP=%.4f bestInt=%.4f %s%s%s",
                nodeId, depth, lpObjective, bestIntegerObjective,
                explored ? "EXPLORED " : "",
                prunedByBound ? "PRUNED " : "",
                prunedByInfeasibility ? "INFEASIBLE " : "");
    }
}
