package nl.metafactory.aicontrol.api;

import nl.metafactory.aicontrol.generated.api.ProjectApi;
import nl.metafactory.aicontrol.model.NewProjectFlagRequest;
import nl.metafactory.aicontrol.model.ProjectDto;
import nl.metafactory.aicontrol.model.ProjectRequest;
import nl.metafactory.aicontrol.projectaccess.app.ProjectAccessPolicy;
import nl.metafactory.aicontrol.service.ProjectService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

// Listing requires openjcockpit-viewer and is limited to the caller's linked projects (admins see all);
// create/update/activate/deactivate/new-project require openjcockpit-admin. Enforced by the URL rules
// in config/SecurityConfig (deny by default).
@RestController
public class ProjectController implements ProjectApi {

    private final ProjectService service;
    private final ProjectAccessPolicy accessPolicy;

    public ProjectController(ProjectService service, ProjectAccessPolicy accessPolicy) {
        this.service = service;
        this.accessPolicy = accessPolicy;
    }

    @Override
    public ResponseEntity<List<ProjectDto>> listActive() {
        return ResponseEntity.ok(service.listActive(accessPolicy.currentScope()));
    }

    @Override
    public ResponseEntity<List<ProjectDto>> listAll() {
        return ResponseEntity.ok(service.listAll(accessPolicy.currentScope()));
    }

    @Override
    public ResponseEntity<ProjectDto> create(ProjectRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(req));
    }

    @Override
    public ResponseEntity<ProjectDto> update(UUID id, ProjectRequest req) {
        return ResponseEntity.ok(service.update(id, req));
    }

    @Override
    public ResponseEntity<Void> activate(UUID id) {
        service.setActive(id, (short) 1);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<Void> deactivate(UUID id) {
        service.setActive(id, (short) 0);
        return ResponseEntity.noContent().build();
    }

    @Override
    public ResponseEntity<Void> setNewProject(UUID id, NewProjectFlagRequest req) {
        service.setNewProject(id, req.newProject());
        return ResponseEntity.noContent().build();
    }
}