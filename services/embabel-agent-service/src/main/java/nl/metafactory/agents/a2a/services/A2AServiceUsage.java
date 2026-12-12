package nl.metafactory.agents.a2a.services;

import java.util.List;

/** Which workflows still use an A2A service; a service in use cannot be deleted. */
public interface A2AServiceUsage {

    /** Ids of the workflows with at least one agent of the service, sorted. */
    List<String> workflowsUsing(String serviceId);
}
