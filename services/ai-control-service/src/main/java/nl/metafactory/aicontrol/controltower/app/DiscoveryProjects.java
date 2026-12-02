package nl.metafactory.aicontrol.controltower.app;

import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Project lookups for ControlTower. Who may reach a project is enforced by the project access filter. */
@Component
public class DiscoveryProjects {

    private final ProjectRepository projects;

    public DiscoveryProjects(ProjectRepository projects) {
        this.projects = projects;
    }

    public Project require(UUID projectId) {
        return projects.findById(projectId).orElseThrow(() ->
                new ControlTowerException(ControlTowerException.Code.PROJECT_NOT_FOUND, "Project not found"));
    }

    public Project requireActive(UUID projectId) {
        Project project = require(projectId);
        if (project.getActive() != 1) {
            throw new ControlTowerException(ControlTowerException.Code.PROJECT_INACTIVE, "The project is inactive");
        }
        return project;
    }
}
