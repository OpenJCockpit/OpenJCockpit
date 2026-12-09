package nl.metafactory.aicontrol.projectaccess.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Grants one IAM account access to one project. Immutable once persisted; revoking deletes the link. */
@Entity
@Table(name = "project_account_links")
public class ProjectAccountLink {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false, updatable = false)
    private UUID projectId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private String accountId;

    @Column(name = "display_name", updatable = false)
    private String displayName;

    @Column(name = "assigned_by", nullable = false, updatable = false)
    private String assignedBy;

    @Column(name = "assigned_at", nullable = false, updatable = false)
    private Instant assignedAt;

    protected ProjectAccountLink() {
    }

    private ProjectAccountLink(UUID projectId, String accountId, String displayName, String assignedBy,
                               Instant assignedAt) {
        this.id = UUID.randomUUID();
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.accountId = Objects.requireNonNull(accountId, "accountId");
        this.displayName = displayName;
        this.assignedBy = Objects.requireNonNull(assignedBy, "assignedBy");
        this.assignedAt = Objects.requireNonNull(assignedAt, "assignedAt");
    }

    public static ProjectAccountLink assign(UUID projectId, String accountId, String displayName,
                                            String assignedBy, Instant assignedAt) {
        return new ProjectAccountLink(projectId, accountId, displayName, assignedBy, assignedAt);
    }

    public UUID getProjectId() { return projectId; }
    public String getAccountId() { return accountId; }
    public String getDisplayName() { return displayName; }
    public String getAssignedBy() { return assignedBy; }
    public Instant getAssignedAt() { return assignedAt; }
}
