-- Schéma initial de user-service (repris de l'entité User du socle + compteur d'échecs de connexion).
-- SQL compatible PostgreSQL et H2 (mode PostgreSQL, utilisé par les tests).
CREATE TABLE users (
    id                    UUID                     NOT NULL,
    phone_number          VARCHAR(10)              NOT NULL,
    first_name            VARCHAR(100)             NOT NULL,
    last_name             VARCHAR(100)             NOT NULL,
    email                 VARCHAR(150),
    national_id           VARCHAR(20)              NOT NULL,
    role                  VARCHAR(20)              NOT NULL,
    status                VARCHAR(20)              NOT NULL,
    password_hash         VARCHAR(100)             NOT NULL,
    must_change_password  BOOLEAN                  NOT NULL,
    failed_login_attempts INTEGER                  NOT NULL DEFAULT 0,
    created_at            TIMESTAMP WITH TIME ZONE NOT NULL,
    created_by            UUID,
    version               BIGINT,
    CONSTRAINT pk_users PRIMARY KEY (id),
    CONSTRAINT uk_users_phone_number UNIQUE (phone_number),
    CONSTRAINT uk_users_national_id UNIQUE (national_id),
    CONSTRAINT ck_users_role CHECK (role IN ('ADMIN', 'AGENT', 'CLIENT')),
    CONSTRAINT ck_users_status CHECK (status IN ('ACTIVE', 'BLOCKED')),
    CONSTRAINT ck_users_failed_login_attempts CHECK (failed_login_attempts >= 0)
);

CREATE INDEX idx_users_role ON users (role);
