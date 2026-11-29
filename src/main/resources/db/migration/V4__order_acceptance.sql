-- Store accept and reject (BR-ORD-08, BR-ORD-16, BR-STO-05, BR-STO-08). All new columns are nullable or defaulted, so
-- instances still on V3 code keep inserting and updating orders during the rollout. The CHECKs that need every
-- instance on this code (accept_due_at set on every waiting order, accepted_at on every ACCEPTED one) come in V5.

-- Fail fast instead of queueing behind running transactions and blocking every query on orders (rolling deploy).
SET LOCAL lock_timeout = '5s';

ALTER TABLE orders
    -- Snapshot of the store's order-quote at placement (decision Q-D).
    ADD COLUMN auto_accept         BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN preparation_minutes INT,
    -- Set when the stock is confirmed (store without auto-accept): the store must answer before it.
    ADD COLUMN accept_due_at       TIMESTAMPTZ,
    ADD COLUMN accepted_at         TIMESTAMPTZ,
    ADD COLUMN promised_ready_at   TIMESTAMPTZ,
    -- When an order the store could see was accepted or rejected; never set for orders the store never saw.
    ADD COLUMN decided_at          TIMESTAMPTZ,
    ADD COLUMN reject_reason       VARCHAR(30),
    ADD CONSTRAINT ck_orders_preparation CHECK (preparation_minutes > 0),
    ADD CONSTRAINT ck_orders_reject_reason CHECK (reject_reason IN ('OUT_OF_STOCK', 'TOO_BUSY', 'STORE_CLOSING',
                                                                    'OTHER', 'ACCEPT_TIMEOUT')),
    -- The store decides only on orders it could see (BR-ORD-16): the columns are new, so no row violates it.
    ADD CONSTRAINT ck_orders_decided_confirmed CHECK (decided_at IS NULL OR confirmed_at IS NOT NULL);

-- Orders already waiting for the store get a deadline (only local data exists: the PlaceCheckout listener is off, D1).
-- Overdue ones are rejected by the first deadline-job run, which returns their stock. V5 repeats this statement for
-- rows written by V3 code during the rollout.
UPDATE orders
SET accept_due_at = COALESCE(confirmed_at, updated_at) + INTERVAL '5 minutes'
WHERE status = 'PLACED'
  AND stock_state = 'CONFIRMED'
  AND accept_due_at IS NULL;

-- The deadline job: orders waiting for the store, by deadline.
CREATE INDEX ix_orders_accept_due ON orders (accept_due_at)
    WHERE status = 'PLACED' AND stock_state = 'CONFIRMED';
-- The store's list of orders waiting for it (keyset on accept_due_at, id).
CREATE INDEX ix_orders_store_awaiting ON orders (store_id, accept_due_at, id)
    WHERE status = 'PLACED' AND stock_state = 'CONFIRMED';
-- The store's lists of decided orders (keyset on decided_at DESC, id DESC).
CREATE INDEX ix_orders_store_decided ON orders (store_id, status, decided_at DESC, id DESC)
    WHERE decided_at IS NOT NULL;
