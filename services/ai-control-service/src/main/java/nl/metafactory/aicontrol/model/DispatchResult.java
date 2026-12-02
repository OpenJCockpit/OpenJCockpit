package nl.metafactory.aicontrol.model;

/** Outcome of dispatching one ControlTower spec to the spec queue. */
public enum DispatchResult {
    QUEUED,
    NOT_ON_BASE_BRANCH,
    REJECTED
}
