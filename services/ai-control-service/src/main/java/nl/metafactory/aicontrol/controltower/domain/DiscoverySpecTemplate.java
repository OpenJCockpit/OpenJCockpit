package nl.metafactory.aicontrol.controltower.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A Markdown spec format with named placeholders; see {@link SpecRenderer}. Immutable once created. */
@Entity
@Table(name = "discovery_spec_templates")
public class DiscoverySpecTemplate {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, length = 160, updatable = false)
    private String name;

    @Column(nullable = false, columnDefinition = "TEXT", updatable = false)
    private String content;

    @Column(name = "default_template", nullable = false, updatable = false)
    private boolean defaultTemplate;

    @Column(name = "built_in", nullable = false, updatable = false)
    private boolean builtIn;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected DiscoverySpecTemplate() {
    }

    public DiscoverySpecTemplate(String name, String content, boolean defaultTemplate, boolean builtIn, Instant at) {
        this.id = UUID.randomUUID();
        this.name = name;
        this.content = content;
        this.defaultTemplate = defaultTemplate;
        this.builtIn = builtIn;
        this.createdAt = at;
    }

    public UUID getId() { return id; }
    public String getName() { return name; }
    public String getContent() { return content; }
    public boolean isDefaultTemplate() { return defaultTemplate; }
    public boolean isBuiltIn() { return builtIn; }
    public Instant getCreatedAt() { return createdAt; }
}
