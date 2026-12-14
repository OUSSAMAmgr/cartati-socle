-- CFL-88 : le rôle TEACHER devient RESILIENCE_TESTER (testeur de résilience, seul rôle qui injecte le mode panne
-- du switch). Les comptes existants sont renommés ; l'ancien nom est ensuite refusé par la contrainte.
-- SQL compatible PostgreSQL et H2 (mode PostgreSQL, utilisé par les tests).
ALTER TABLE users DROP CONSTRAINT ck_users_role;
UPDATE users SET role = 'RESILIENCE_TESTER' WHERE role = 'TEACHER';
ALTER TABLE users ADD CONSTRAINT ck_users_role
    CHECK (role IN ('ADMIN', 'AGENT', 'CLIENT', 'MERCHANT', 'RESILIENCE_TESTER'));
