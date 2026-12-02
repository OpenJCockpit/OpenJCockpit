CREATE TABLE project_account_links (
    id            UUID NOT NULL PRIMARY KEY,
    project_id    UUID NOT NULL,
    account_id    VARCHAR(255) NOT NULL,
    display_name  VARCHAR(255),
    assigned_by   VARCHAR(255) NOT NULL,
    assigned_at   TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_project_account_links_project FOREIGN KEY (project_id) REFERENCES projects (id),
    CONSTRAINT uq_project_account_links UNIQUE (project_id, account_id)
);
CREATE INDEX idx_project_account_links_account ON project_account_links (account_id);
