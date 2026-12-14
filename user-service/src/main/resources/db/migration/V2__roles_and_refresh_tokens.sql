-- Lot L04 (CFL-12) : rôles MERCHANT et TEACHER, refresh tokens à usage unique.
-- SQL compatible PostgreSQL et H2 (mode PostgreSQL, utilisé par les tests).
ALTER TABLE users DROP CONSTRAINT ck_users_role;
ALTER TABLE users ADD CONSTRAINT ck_users_role
    CHECK (role IN ('ADMIN', 'AGENT', 'CLIENT', 'MERCHANT', 'TEACHER'));

-- Le refresh token n'est jamais stocké en clair : seulement son empreinte SHA-256 (hex).
-- Rotation : chaque utilisation le révoque (revoked_at) et en émet un nouveau. Réutiliser un token révoqué
-- trahit un vol : tous les refresh tokens de l'utilisateur sont alors révoqués.
CREATE TABLE refresh_tokens (
    id          UUID                     NOT NULL,
    user_id     UUID                     NOT NULL,
    token_hash  CHAR(64)                 NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at  TIMESTAMP WITH TIME ZONE,
    CONSTRAINT pk_refresh_tokens PRIMARY KEY (id),
    CONSTRAINT uk_refresh_tokens_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_tokens_user FOREIGN KEY (user_id) REFERENCES users (id)
);

CREATE INDEX idx_refresh_tokens_user ON refresh_tokens (user_id);
