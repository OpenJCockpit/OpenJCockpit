package nl.metafactory.aicontrol.model;

/** ControlTower interview lifecycle; ASSESSING and GENERATING wait for an assistant run. */
public enum InterviewStatus {
    ACTIVE,
    ASSESSING,
    COMPLETE,
    GENERATING,
    GENERATED
}
