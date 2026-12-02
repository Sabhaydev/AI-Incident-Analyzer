-- Core schema for embedded H2 (local profile). Generated from the PostgreSQL migration; keep in sync.

CREATE TABLE users (
    id             UUID PRIMARY KEY,
    email          VARCHAR(254) NOT NULL UNIQUE,
    display_name   VARCHAR(120) NOT NULL,
    password_hash  VARCHAR(100),
    external_id    VARCHAR(200),
    role           VARCHAR(20)  NOT NULL,
    status         VARCHAR(20)  NOT NULL,
    created_at     TIMESTAMP WITH TIME ZONE  NOT NULL,
    last_login_at  TIMESTAMP WITH TIME ZONE
);

CREATE TABLE monitored_services (
    id               UUID PRIMARY KEY,
    name             VARCHAR(120) NOT NULL,
    environment      VARCHAR(40)  NOT NULL,
    owner_team       VARCHAR(120),
    criticality      VARCHAR(20)  NOT NULL,
    description      VARCHAR(1000000),
    detection_config JSON,
    metadata         JSON,
    created_at       TIMESTAMP WITH TIME ZONE  NOT NULL,
    last_seen_at     TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_service_name_env UNIQUE (name, environment)
);

CREATE TABLE service_dependencies (
    id             UUID PRIMARY KEY,
    service_id     UUID NOT NULL REFERENCES monitored_services (id) ON DELETE CASCADE,
    depends_on_id  UUID NOT NULL REFERENCES monitored_services (id) ON DELETE CASCADE,
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_dependency UNIQUE (service_id, depends_on_id)
);

CREATE TABLE log_events (
    id             UUID PRIMARY KEY,
    event_id       VARCHAR(100) NOT NULL UNIQUE,
    ts             TIMESTAMP WITH TIME ZONE  NOT NULL,
    received_at    TIMESTAMP WITH TIME ZONE  NOT NULL,
    service_id     UUID NOT NULL REFERENCES monitored_services (id),
    environment    VARCHAR(40)  NOT NULL,
    level          VARCHAR(10)  NOT NULL,
    message        VARCHAR(1000000)         NOT NULL,
    exception_type VARCHAR(300),
    stack_trace    VARCHAR(1000000),
    fingerprint    VARCHAR(32)  NOT NULL,
    trace_id       VARCHAR(100),
    request_id     VARCHAR(100),
    host           VARCHAR(200),
    container      VARCHAR(200),
    http_status    INTEGER,
    endpoint       VARCHAR(500),
    latency_ms     INTEGER,
    metadata       JSON
);
CREATE INDEX ix_log_events_ts ON log_events (ts);
CREATE INDEX ix_log_events_service_ts ON log_events (service_id, ts);
CREATE INDEX ix_log_events_level_ts ON log_events (level, ts);
CREATE INDEX ix_log_events_fingerprint ON log_events (fingerprint);
CREATE INDEX ix_log_events_trace ON log_events (trace_id);
CREATE INDEX ix_log_events_request ON log_events (request_id);

CREATE TABLE quarantined_events (
    id           UUID PRIMARY KEY,
    received_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    source       VARCHAR(40) NOT NULL,
    reason       VARCHAR(500) NOT NULL,
    raw_payload  VARCHAR(1000000)
);
CREATE INDEX ix_quarantine_received ON quarantined_events (received_at);

CREATE SEQUENCE incident_number_seq START WITH 1001;

CREATE TABLE incidents (
    id                 UUID PRIMARY KEY,
    number             BIGINT       NOT NULL UNIQUE,
    title              VARCHAR(300) NOT NULL,
    severity           VARCHAR(10)  NOT NULL,
    status             VARCHAR(20)  NOT NULL,
    primary_service_id UUID REFERENCES monitored_services (id),
    started_at         TIMESTAMP WITH TIME ZONE  NOT NULL,
    last_event_at      TIMESTAMP WITH TIME ZONE  NOT NULL,
    acknowledged_at    TIMESTAMP WITH TIME ZONE,
    mitigated_at       TIMESTAMP WITH TIME ZONE,
    resolved_at        TIMESTAMP WITH TIME ZONE,
    closed_at          TIMESTAMP WITH TIME ZONE,
    confidence         DOUBLE PRECISION,
    score              DOUBLE PRECISION NOT NULL,
    root_cause         VARCHAR(1000000),
    resolution_summary VARCHAR(1000000),
    assignee_id        UUID REFERENCES users (id),
    team               VARCHAR(120),
    fingerprint        VARCHAR(32),
    detection_rule     VARCHAR(60)  NOT NULL,
    signals            JSON,
    affected_services  JSON,
    event_count        INTEGER      NOT NULL,
    created_at         TIMESTAMP WITH TIME ZONE  NOT NULL,
    updated_at         TIMESTAMP WITH TIME ZONE  NOT NULL,
    version            BIGINT       NOT NULL
);
CREATE INDEX ix_incidents_status ON incidents (status);
CREATE INDEX ix_incidents_started ON incidents (started_at);
CREATE INDEX ix_incidents_service ON incidents (primary_service_id);

CREATE TABLE incident_events (
    id            UUID PRIMARY KEY,
    incident_id   UUID NOT NULL REFERENCES incidents (id) ON DELETE CASCADE,
    log_event_id  UUID NOT NULL REFERENCES log_events (id) ON DELETE CASCADE,
    relation_type VARCHAR(30) NOT NULL,
    score         DOUBLE PRECISION NOT NULL,
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_incident_event UNIQUE (incident_id, log_event_id)
);
CREATE INDEX ix_incident_events_incident ON incident_events (incident_id);

CREATE TABLE incident_timeline (
    id          UUID PRIMARY KEY,
    incident_id UUID NOT NULL REFERENCES incidents (id) ON DELETE CASCADE,
    type        VARCHAR(40) NOT NULL,
    actor_id    UUID,
    actor_name  VARCHAR(120),
    from_value  VARCHAR(60),
    to_value    VARCHAR(60),
    message     VARCHAR(1000000),
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_timeline_incident ON incident_timeline (incident_id, created_at);

CREATE TABLE comments (
    id          UUID PRIMARY KEY,
    incident_id UUID NOT NULL REFERENCES incidents (id) ON DELETE CASCADE,
    user_id     UUID NOT NULL REFERENCES users (id),
    body        VARCHAR(1000000) NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_comments_incident ON comments (incident_id, created_at);

CREATE TABLE ai_analyses (
    id                     UUID PRIMARY KEY,
    incident_id            UUID NOT NULL REFERENCES incidents (id) ON DELETE CASCADE,
    status                 VARCHAR(20) NOT NULL,
    summary                VARCHAR(1000000),
    probable_root_cause    VARCHAR(1000000),
    severity               VARCHAR(10),
    confidence             DOUBLE PRECISION,
    affected_services      JSON,
    evidence               JSON,
    alternative_hypotheses JSON,
    recommendations        JSON,
    sources                JSON,
    provider               VARCHAR(60),
    model                  VARCHAR(120),
    prompt_version         VARCHAR(40),
    degraded               BOOLEAN NOT NULL,
    error                  VARCHAR(1000000),
    latency_ms             BIGINT,
    input_tokens           INTEGER,
    output_tokens          INTEGER,
    requested_by           VARCHAR(254),
    created_at             TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_analyses_incident ON ai_analyses (incident_id, created_at);

CREATE TABLE knowledge_documents (
    id           UUID PRIMARY KEY,
    title        VARCHAR(300) NOT NULL,
    source_type  VARCHAR(30)  NOT NULL,
    file_name    VARCHAR(300),
    content_type VARCHAR(120),
    checksum     VARCHAR(64)  NOT NULL,
    status       VARCHAR(20)  NOT NULL,
    version      INTEGER      NOT NULL,
    chunk_count  INTEGER      NOT NULL,
    error        VARCHAR(1000000),
    tags         JSON,
    uploaded_by  VARCHAR(254),
    created_at   TIMESTAMP WITH TIME ZONE  NOT NULL,
    updated_at   TIMESTAMP WITH TIME ZONE  NOT NULL
);

CREATE TABLE knowledge_chunks (
    id              UUID PRIMARY KEY,
    document_id     UUID NOT NULL REFERENCES knowledge_documents (id) ON DELETE CASCADE,
    chunk_index     INTEGER NOT NULL,
    content         VARCHAR(1000000) NOT NULL,
    embedding       VARCHAR(1000000),
    embedding_model VARCHAR(120),
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX ix_chunks_document ON knowledge_chunks (document_id, chunk_index);

CREATE TABLE audit_events (
    id            UUID PRIMARY KEY,
    user_id       UUID,
    actor_email   VARCHAR(254),
    action        VARCHAR(60)  NOT NULL,
    resource_type VARCHAR(60),
    resource_id   VARCHAR(100),
    outcome       VARCHAR(20)  NOT NULL,
    ip            VARCHAR(64),
    metadata      JSON,
    ts            TIMESTAMP WITH TIME ZONE  NOT NULL
);
CREATE INDEX ix_audit_ts ON audit_events (ts);
CREATE INDEX ix_audit_action ON audit_events (action);
