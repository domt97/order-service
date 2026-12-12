-- The staff member behind a STORE decision (BR-USR-07, ADR 0008): the IdP subject, never an email or name. NULL for a
-- SYSTEM action and for rows written before identity existed. Nothing writes it yet (expand step): the history insert
-- names its columns, so instances without this column keep working during a rolling deploy.

-- Fail fast instead of queueing behind running transactions and blocking every query on order_transitions.
SET LOCAL lock_timeout = '5s';

-- Every existing row is NULL, so the CHECK holds for all of them (no NOT VALID / VALIDATE split needed).
ALTER TABLE order_transitions
    ADD COLUMN actor_user_id VARCHAR(255) NULL,
    ADD CONSTRAINT ck_order_transitions_actor_user CHECK (actor_user_id IS NULL OR actor = 'STORE');
