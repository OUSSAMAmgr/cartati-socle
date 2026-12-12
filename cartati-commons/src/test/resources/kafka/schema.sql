-- Même DDL que celle à recopier dans la migration Flyway de chaque service (README de cartati-commons)
CREATE TABLE IF NOT EXISTS outbox_events (
    id              UUID         PRIMARY KEY,
    topic           VARCHAR(100) NOT NULL,
    message_key     VARCHAR(100) NOT NULL,
    event_type      VARCHAR(60)  NOT NULL,
    transaction_id  UUID         NOT NULL,
    payload         TEXT         NOT NULL,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    published_at    TIMESTAMP WITH TIME ZONE,
    attempts        INTEGER      NOT NULL,
    last_error      VARCHAR(500)
);
CREATE INDEX IF NOT EXISTS ix_outbox_events_pending ON outbox_events (created_at) WHERE published_at IS NULL;
CREATE TABLE IF NOT EXISTS processed_events (
    event_id      UUID        NOT NULL,
    consumer      VARCHAR(64) NOT NULL,
    processed_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (event_id, consumer)
);
CREATE TABLE IF NOT EXISTS received_events (
    event_id  UUID NOT NULL,
    note      VARCHAR(100) NOT NULL
);
