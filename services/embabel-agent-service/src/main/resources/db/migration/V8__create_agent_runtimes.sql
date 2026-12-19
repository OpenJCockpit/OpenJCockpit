-- Agent runtimes that reported themselves (PUT /internal/agent-runtime/v1/runtimes/{id}). The status is the outcome of
-- this service's last heartbeat. base_url is an internal address: it is never returned by the API.
CREATE TABLE agent_runtimes (
    id                 VARCHAR(64)   PRIMARY KEY,
    name               VARCHAR(100)  NOT NULL,
    base_url           VARCHAR(2048) NOT NULL,
    status             VARCHAR(8)    NOT NULL,
    registered_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    last_heartbeat_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT agent_runtimes_status CHECK (status IN ('UP', 'DOWN'))
);
