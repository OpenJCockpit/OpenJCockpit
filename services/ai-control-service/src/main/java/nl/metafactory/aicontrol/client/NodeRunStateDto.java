package nl.metafactory.aicontrol.client;

/** Run-time state of one graph node: PENDING, RUNNING, AWAITING_APPROVAL, OK, FAILED or SKIPPED, and its execution count. */
public record NodeRunStateDto(String status, int iteration) {
}
