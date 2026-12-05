package nl.metafactory.aicontrol.client;

import java.util.List;

public record WorkflowGraphConversionReportDto(
        String workflowId,
        String outcome,
        WorkflowGraphStatus graphStatus,
        List<String> warnings
) {
}
