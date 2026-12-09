-- ControlTower (migrated from OpenJControlTower): interview templates, spec templates, discovery interviews and
-- the small, dependency-aware specs generated from them. Questions, answers and dependencies are JSON arrays.
CREATE TABLE discovery_interview_templates (
    id              UUID NOT NULL PRIMARY KEY,
    name            VARCHAR(160) NOT NULL,
    kind            VARCHAR(20) NOT NULL,
    questions_json  TEXT NOT NULL,
    built_in        BOOLEAN NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT ck_discovery_interview_templates_kind CHECK (kind IN ('PROJECT', 'FEATURE'))
);

CREATE TABLE discovery_spec_templates (
    id               UUID NOT NULL PRIMARY KEY,
    name             VARCHAR(160) NOT NULL,
    content          TEXT NOT NULL,
    default_template BOOLEAN NOT NULL DEFAULT FALSE,
    built_in         BOOLEAN NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE discovery_interviews (
    id                     UUID NOT NULL PRIMARY KEY,
    project_id             UUID NOT NULL,
    template_id            UUID NOT NULL,
    kind                   VARCHAR(20) NOT NULL,
    title                  VARCHAR(300) NOT NULL,
    status                 VARCHAR(20) NOT NULL,
    answers_json           TEXT NOT NULL,
    question_index         INTEGER NOT NULL,
    follow_ups             INTEGER NOT NULL,
    current_question       TEXT NOT NULL,
    assistant_run_id       VARCHAR(200),
    assistant_message      VARCHAR(1000),
    generation_template_id UUID,
    generation_workflow_id VARCHAR(200),
    created_by             VARCHAR(255),
    created_at             TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at             TIMESTAMP WITH TIME ZONE NOT NULL,
    version                BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_discovery_interviews_project FOREIGN KEY (project_id) REFERENCES projects (id),
    CONSTRAINT fk_discovery_interviews_template FOREIGN KEY (template_id) REFERENCES discovery_interview_templates (id),
    CONSTRAINT ck_discovery_interviews_status
        CHECK (status IN ('ACTIVE', 'ASSESSING', 'COMPLETE', 'GENERATING', 'GENERATED'))
);
CREATE INDEX idx_discovery_interviews_project ON discovery_interviews (project_id, created_at);
CREATE INDEX idx_discovery_interviews_template ON discovery_interviews (template_id, status);

CREATE TABLE discovery_specs (
    id                UUID NOT NULL PRIMARY KEY,
    project_id        UUID NOT NULL,
    interview_id      UUID NOT NULL,
    ordinal           INTEGER NOT NULL,
    title             VARCHAR(300) NOT NULL,
    slug              VARCHAR(120) NOT NULL,
    status            VARCHAR(20) NOT NULL,
    body              TEXT NOT NULL,
    depends_on_json   TEXT NOT NULL,
    spec_file         VARCHAR(280),
    branch            VARCHAR(255),
    commit_hash       VARCHAR(64),
    pull_request_url  VARCHAR(1000),
    queue_item_id     UUID,
    created_by        VARCHAR(255),
    approved_by       VARCHAR(255),
    approved_at       TIMESTAMP WITH TIME ZONE,
    dispatched_by     VARCHAR(255),
    dispatched_at     TIMESTAMP WITH TIME ZONE,
    created_at        TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at        TIMESTAMP WITH TIME ZONE NOT NULL,
    version           BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_discovery_specs_project FOREIGN KEY (project_id) REFERENCES projects (id),
    CONSTRAINT fk_discovery_specs_interview FOREIGN KEY (interview_id) REFERENCES discovery_interviews (id),
    CONSTRAINT uq_discovery_specs_spec_file UNIQUE (project_id, spec_file),
    CONSTRAINT uq_discovery_specs_ordinal UNIQUE (project_id, ordinal),
    CONSTRAINT ck_discovery_specs_status CHECK (status IN ('DRAFT', 'APPROVED', 'DISPATCHED', 'DONE'))
);
