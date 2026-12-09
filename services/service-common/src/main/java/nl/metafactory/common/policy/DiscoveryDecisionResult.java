package nl.metafactory.common.policy;

/**
 * The outcome of a {@link DiscoveryDecisionRequest}. {@code policyUnavailable}: OPA could not be asked and the
 * configured fail mode decided.
 */
public record DiscoveryDecisionResult(boolean allowed, String reason, boolean policyUnavailable) {
}
