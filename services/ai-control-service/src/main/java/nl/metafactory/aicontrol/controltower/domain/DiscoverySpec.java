package nl.metafactory.aicontrol.controltower.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import nl.metafactory.aicontrol.model.DiscoverySpecStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A small, independently testable spec generated from an interview. Its dependencies are prerequisites: a spec is
 * ready only when it is APPROVED and every dependency is DONE. Approval publishes it to its own spec branch;
 * dispatch puts it in the project's spec queue; DONE follows from the queue item.
 */
@Entity
@Table(name = "discovery_specs")
public class DiscoverySpec {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "project_id", nullable = false, updatable = false)
    private UUID projectId;

    @Column(name = "interview_id", nullable = false, updatable = false)
    private UUID interviewId;

    /** 1, 2, 3, ... per project in creation order: the order the dependency graph keeps for ties. */
    @Column(nullable = false, updatable = false)
    private int ordinal;

    @Column(nullable = false, length = 300, updatable = false)
    private String title;

    @Column(nullable = false, length = 120, updatable = false)
    private String slug;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DiscoverySpecStatus status;

    @Column(nullable = false, columnDefinition = "TEXT", updatable = false)
    private String body;

    @Column(name = "depends_on_json", nullable = false, columnDefinition = "TEXT", updatable = false)
    private String dependsOnJson;

    @Column(name = "spec_file", length = 280)
    private String specFile;

    @Column(length = 255)
    private String branch;

    @Column(name = "commit_hash", length = 64)
    private String commitHash;

    @Column(name = "pull_request_url", length = 1000)
    private String pullRequestUrl;

    @Column(name = "queue_item_id")
    private UUID queueItemId;

    @Column(name = "created_by", length = 255, updatable = false)
    private String createdBy;

    @Column(name = "approved_by", length = 255)
    private String approvedBy;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "dispatched_by", length = 255)
    private String dispatchedBy;

    @Column(name = "dispatched_at")
    private Instant dispatchedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    protected DiscoverySpec() {
    }

    public DiscoverySpec(UUID id, UUID projectId, UUID interviewId, int ordinal, String title, String slug,
                         String body, List<UUID> dependsOn, String createdBy, Instant at) {
        this.id = id;
        this.projectId = projectId;
        this.interviewId = interviewId;
        this.ordinal = ordinal;
        this.title = title;
        this.slug = slug;
        this.status = DiscoverySpecStatus.DRAFT;
        this.body = body;
        this.dependsOnJson = DiscoveryJson.write(List.copyOf(dependsOn));
        this.createdBy = createdBy;
        this.createdAt = at;
        this.updatedAt = at;
    }

    /** Pushed to {@code branch} as {@code specs/<specFile>}. */
    public void approve(String newSpecFile, String newBranch, String newCommitHash, String newPullRequestUrl,
                        String approver, Instant at) {
        requireStatus(DiscoverySpecStatus.DRAFT);
        this.status = DiscoverySpecStatus.APPROVED;
        this.specFile = newSpecFile;
        this.branch = newBranch;
        this.commitHash = newCommitHash;
        this.pullRequestUrl = newPullRequestUrl;
        this.approvedBy = approver;
        this.approvedAt = at;
        this.updatedAt = at;
    }

    public void dispatch(UUID newQueueItemId, String dispatcher, Instant at) {
        requireStatus(DiscoverySpecStatus.APPROVED);
        this.status = DiscoverySpecStatus.DISPATCHED;
        this.queueItemId = newQueueItemId;
        this.dispatchedBy = dispatcher;
        this.dispatchedAt = at;
        this.updatedAt = at;
    }

    /** The queue item landed: merged, or completed without changes. */
    public void markDone(Instant at) {
        requireStatus(DiscoverySpecStatus.DISPATCHED);
        this.status = DiscoverySpecStatus.DONE;
        this.updatedAt = at;
    }

    /** The queue item was skipped or removed: the spec may be dispatched again. */
    public void returnToApproved(Instant at) {
        requireStatus(DiscoverySpecStatus.DISPATCHED);
        this.status = DiscoverySpecStatus.APPROVED;
        this.queueItemId = null;
        this.dispatchedBy = null;
        this.dispatchedAt = null;
        this.updatedAt = at;
    }

    private void requireStatus(DiscoverySpecStatus expected) {
        if (status != expected) {
            throw new IllegalStateException("Spec is " + status + ", expected " + expected);
        }
    }

    public UUID getId() { return id; }
    public UUID getProjectId() { return projectId; }
    public UUID getInterviewId() { return interviewId; }
    public int getOrdinal() { return ordinal; }
    public String getTitle() { return title; }
    public String getSlug() { return slug; }
    public DiscoverySpecStatus getStatus() { return status; }
    public String getBody() { return body; }
    public List<UUID> getDependsOn() { return DiscoveryJson.ids(dependsOnJson); }
    public String getSpecFile() { return specFile; }
    public String getBranch() { return branch; }
    public String getCommitHash() { return commitHash; }
    public String getPullRequestUrl() { return pullRequestUrl; }
    public UUID getQueueItemId() { return queueItemId; }
    public String getCreatedBy() { return createdBy; }
    public String getApprovedBy() { return approvedBy; }
    public Instant getApprovedAt() { return approvedAt; }
    public String getDispatchedBy() { return dispatchedBy; }
    public Instant getDispatchedAt() { return dispatchedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
