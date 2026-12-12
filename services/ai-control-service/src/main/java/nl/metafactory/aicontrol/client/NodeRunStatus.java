package nl.metafactory.aicontrol.client;

/** The values {@link NodeRunStateDto#status()} takes, as named in the contract. */
public enum NodeRunStatus {
    PENDING, RUNNING, AWAITING_APPROVAL, OK, FAILED, SKIPPED
}
