package nl.metafactory.aicontrol.projectaccess.app;

import java.util.Set;
import java.util.UUID;

/** The projects a caller may access: every project, or only an explicit set. */
public sealed interface ProjectAccessScope {

    boolean includes(UUID projectId);

    static ProjectAccessScope unrestricted() {
        return Unrestricted.INSTANCE;
    }

    static ProjectAccessScope limitedTo(Set<UUID> projectIds) {
        return new Limited(Set.copyOf(projectIds));
    }

    enum Unrestricted implements ProjectAccessScope {
        INSTANCE;

        @Override
        public boolean includes(UUID projectId) {
            return true;
        }
    }

    record Limited(Set<UUID> projectIds) implements ProjectAccessScope {

        @Override
        public boolean includes(UUID projectId) {
            return projectIds.contains(projectId);
        }
    }
}
