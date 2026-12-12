package nl.metafactory.agents.graph;

import nl.metafactory.agents.approval.model.ApprovalGateState;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Per-run state of the graph interpreter (graph-execution spec section 4), held by
 * {@code PipelineState#graph()}. Keyed by node execution ({@code <nodeId>#<n>}), not by agent reference, and
 * embeds the graph document the run started with, so a parked run resumes against that graph even if the
 * workflow is edited meanwhile.
 */
public final class GraphRunState {

    /** A token waiting to enter {@code nodeId}; {@code skip} marks a dead branch (a path not taken or failed). */
    public record Token(String nodeId, String viaEdge, String fromExecution, boolean skip) {
    }

    /** What an approval node's decision tells the interpreter to do when the run resumes. */
    public record PendingDecision(String nodeId, String port, String comment, String actor) {
    }

    private final Map<String, Object> document;
    private final String triggerSource;
    private final GraphModel model;

    /** Output fields per execution key, e.g. {@code agent1#1 -> {text: ...}}. */
    private final Map<String, Map<String, String>> outputs = new LinkedHashMap<>();
    private final Map<String, String> latest = new LinkedHashMap<>();
    private final Deque<Token> frontier = new ArrayDeque<>();
    private final Map<String, Set<String>> delivered = new LinkedHashMap<>();
    private final Map<String, Set<String>> skipped = new LinkedHashMap<>();
    private final Set<String> waveRan = new LinkedHashSet<>();
    private final Map<String, Integer> iterations = new LinkedHashMap<>();
    private final Map<String, ApprovalGateState> approvals = new LinkedHashMap<>();
    private final Set<String> failedNodes = new LinkedHashSet<>();
    private final Set<String> tainted = new LinkedHashSet<>();
    private String openApprovalNode;
    private PendingDecision pendingDecision;
    private boolean seeded;
    private boolean outputReached;
    private int sequence;

    public GraphRunState(Map<String, Object> document, String triggerSource) {
        this.document = document;
        this.triggerSource = triggerSource;
        this.model = GraphModel.parse(document);
    }

    public Map<String, Object> document() {
        return document;
    }

    public GraphModel model() {
        return model;
    }

    public String triggerSource() {
        return triggerSource;
    }

    public Map<String, Map<String, String>> outputs() {
        return outputs;
    }

    public Map<String, String> latest() {
        return latest;
    }

    public Deque<Token> frontier() {
        return frontier;
    }

    public Map<String, Set<String>> delivered() {
        return delivered;
    }

    public Map<String, Set<String>> skipped() {
        return skipped;
    }

    public Set<String> waveRan() {
        return waveRan;
    }

    public Map<String, Integer> iterations() {
        return iterations;
    }

    public Map<String, ApprovalGateState> approvals() {
        return approvals;
    }

    /** Nodes that failed. */
    public Set<String> failedNodes() {
        return failedNodes;
    }

    /** Nodes that failed or were skipped because an input failed; a join with only tainted inputs is a failure. */
    public Set<String> tainted() {
        return tainted;
    }

    public String openApprovalNode() {
        return openApprovalNode;
    }

    public void setOpenApprovalNode(String nodeId) {
        this.openApprovalNode = nodeId;
    }

    public PendingDecision pendingDecision() {
        return pendingDecision;
    }

    public void setPendingDecision(PendingDecision pendingDecision) {
        this.pendingDecision = pendingDecision;
    }

    public boolean seeded() {
        return seeded;
    }

    public void setSeeded(boolean seeded) {
        this.seeded = seeded;
    }

    public boolean outputReached() {
        return outputReached;
    }

    public void setOutputReached(boolean outputReached) {
        this.outputReached = outputReached;
    }

    public int sequence() {
        return sequence;
    }

    public void setSequence(int sequence) {
        this.sequence = sequence;
    }

    /** Starts the next execution of {@code nodeId}; returns its key, {@code nodeId#n}. */
    public String nextExecution(String nodeId) {
        int n = iterations.merge(nodeId, 1, Integer::sum);
        return nodeId + "#" + n;
    }

    public int iterationsOf(String nodeId) {
        return iterations.getOrDefault(nodeId, 0);
    }

    /** Records one execution's output fields and makes it the newest of its node. */
    public void putOutput(String nodeId, String executionKey, Map<String, String> fields) {
        outputs.put(executionKey, fields);
        latest.put(nodeId, executionKey);
    }

    /** The newest execution's field of {@code nodeId}, or null when the node has not produced it. */
    public String latestField(String nodeId, String field) {
        String key = latest.get(nodeId);
        return key == null ? null : outputs.get(key).get(field);
    }

    /** Restores one snapshot's mutable collections (codec use). */
    public void restoreAll(Map<String, Map<String, String>> outputsIn, Map<String, String> latestIn,
                           Iterable<Token> frontierIn, Map<String, Set<String>> deliveredIn,
                           Map<String, Set<String>> skippedIn, Set<String> waveRanIn, Map<String, Integer> iterationsIn,
                           Set<String> failedIn, Set<String> taintedIn) {
        outputs.putAll(outputsIn);
        latest.putAll(latestIn);
        frontierIn.forEach(frontier::add);
        deliveredIn.forEach((k, v) -> delivered.put(k, new LinkedHashSet<>(v)));
        skippedIn.forEach((k, v) -> skipped.put(k, new LinkedHashSet<>(v)));
        waveRan.addAll(waveRanIn);
        iterations.putAll(iterationsIn);
        failedNodes.addAll(failedIn);
        tainted.addAll(taintedIn);
    }
}
