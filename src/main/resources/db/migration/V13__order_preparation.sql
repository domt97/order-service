-- The store's steps after it accepted (BR-ORD-06), and when an order the store saw ended, for its lists of open and ended
-- orders. All columns are nullable, so instances still on V12 code keep working during the rollout.
-- picked_up_at is written by nothing yet: it comes with the delivery.

-- Fail fast instead of queueing behind running transactions and blocking every query on orders (rolling deploy).
SET LOCAL lock_timeout = '5s';

ALTER TABLE orders
    ADD COLUMN preparing_at TIMESTAMPTZ,
    ADD COLUMN ready_at     TIMESTAMPTZ,
    ADD COLUMN picked_up_at TIMESTAMPTZ,
    -- Rejected, cancelled, delivered or not delivered, as far as the store could see the order. No CHECK that an ended order
    -- has it: V12 code ends orders without it during the rollout. Such an order is missing in the list of ended orders until
    -- the next migration repeats the backfill below; it can still be read by its id.
    ADD COLUMN ended_at     TIMESTAMPTZ;

-- updated_at: an order cancelled by code before V12 can have neither of the other two.
UPDATE orders
SET ended_at = COALESCE(cancelled_at, decided_at, updated_at)
WHERE status IN ('REJECTED', 'CANCELLED')
  AND confirmed_at IS NOT NULL;

-- The store's open orders (keyset on accepted_at, id).
CREATE INDEX ix_orders_store_open ON orders (store_id, accepted_at, id)
    WHERE status IN ('ACCEPTED', 'PREPARING', 'READY', 'DELIVERING');
-- The store's ended orders (keyset on ended_at DESC, id DESC).
CREATE INDEX ix_orders_store_ended ON orders (store_id, ended_at DESC, id DESC)
    WHERE ended_at IS NOT NULL AND confirmed_at IS NOT NULL;
