package nl.metafactory.agents.workflow.model;

/**
 * Whether a workflow's linear fields were converted into a graph document (ADR 002, backend spec
 * section 6). {@code NEEDS_ATTENTION} keeps the legacy fields and marks a workflow whose
 * conversion produced warnings, so nothing is dropped silently (decision D5).
 */
public enum WorkflowGraphStatus {
    CONVERTED,
    NEEDS_ATTENTION
}
