package nl.metafactory.agents.a2a.services;

/**
 * Create or update an A2A service. {@code type} is {@code litellm} (default) or {@code agent-runtime}, which has no
 * {@code apiKey}; it cannot change. A blank {@code apiKey} or {@code callerClientSecret} on update keeps the
 * stored value; blank {@code callerTokenUrl} and {@code callerClientId} remove the caller identity.
 * {@code toString} never renders the secrets.
 */
public record A2AServiceRequest(String id, String type, String name, String baseUrl, String publicUrl, String apiKey,
                                String callerTokenUrl, String callerClientId, String callerClientSecret) {

    @Override
    public String toString() {
        return "A2AServiceRequest{id=" + id + ", type=" + type + ", name=" + name + ", baseUrl=" + baseUrl + ", apiKey="
                + (apiKey == null ? "null" : "***") + ", callerClientSecret=" + (callerClientSecret == null ? "null" : "***") + "}";
    }
}
