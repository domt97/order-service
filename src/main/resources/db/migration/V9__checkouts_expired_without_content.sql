-- by-key/expire (ADR 0007) stores EXPIRED for a key that has no row, so no stored outcome: only the key is known, so
-- the row has no content hash and no causing command. Every other row keeps both. Existing rows have both (they were NOT NULL),
-- so the CHECK holds for all of them.
-- Expand step for writers, not for readers: code from before this version cannot read an EXPIRED row. Nothing calls
-- by-key/expire until cart-service's job does, and that starts only when every order-service instance runs this version.

-- Fail fast instead of queueing behind running transactions and blocking every query on checkouts.
SET LOCAL lock_timeout = '5s';

ALTER TABLE checkouts
    ALTER COLUMN content_hash DROP NOT NULL,
    ALTER COLUMN causation_id DROP NOT NULL,
    ADD CONSTRAINT ck_checkouts_content
        CHECK (status = 'EXPIRED' OR (content_hash IS NOT NULL AND causation_id IS NOT NULL));
