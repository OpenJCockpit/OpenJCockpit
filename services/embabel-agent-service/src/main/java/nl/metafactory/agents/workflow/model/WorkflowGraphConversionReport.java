package nl.metafactory.agents.workflow.model;

import java.util.List;

/** One workflow's line in the graph conversion report (admin endpoint and migration runner). */
public record WorkflowGraphConversionReport(String workflowId, String outcome, WorkflowGraphStatus graphStatus,
                                            List<String> warnings) {
}
