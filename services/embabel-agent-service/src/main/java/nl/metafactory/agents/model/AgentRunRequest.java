package nl.metafactory.agents.model;

import nl.metafactory.agents.approval.model.ApprovalGateConfig;

import java.util.List;

public record AgentRunRequest(
        String customerId,
        String specFile,
        List<String> agentIds,
        String requestedBy,
        String repositoryUrl,
        String gitUsername,
        String gitToken,
        ApprovalGateConfig approvalGate,
        // MADP-54: the base branch that agentic branches are cut from and that pull requests
        // target. Resolved once per run at start from the project's defaultBranch
        // (WorkflowStartEnrichmentService); null falls back to openjcockpit.spec-git.base-branch.
        // Like approvalGate, deliberately NOT part of ai-control's AgentRunRequestDto/contract.
        String baseBranch,
        String workflowId,
        String startedBy,
        RunInitiator initiator,
        List<String> chainAncestry,
        // Graph execution: non-null when the run executes a graph (branches, joins, loops) instead of the
        // linear agent chain; agentIds then lists the catalog agents of the graph's agent nodes.
        GraphRunSpec graph
) {
    /** A linear (chain) run request: no graph. */
    public AgentRunRequest(String customerId, String specFile, List<String> agentIds, String requestedBy,
                           String repositoryUrl, String gitUsername, String gitToken, ApprovalGateConfig approvalGate,
                           String baseBranch, String workflowId, String startedBy, RunInitiator initiator,
                           List<String> chainAncestry) {
        this(customerId, specFile, agentIds, requestedBy, repositoryUrl, gitUsername, gitToken, approvalGate,
                baseBranch, workflowId, startedBy, initiator, chainAncestry, null);
    }
}
