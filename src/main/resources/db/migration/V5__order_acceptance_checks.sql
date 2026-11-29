-- The acceptance CHECKs every row must meet (BR-ORD-08, BR-ORD-16, BR-ORD-17). Deploy only when every instance runs
-- code with V4 (pre-V4 code writes a waiting order without a deadline, which the first CHECK refuses). No CHECK names a
-- status after ACCEPTED, and a cancelled order the store saw but never decided is allowed (cancel, Q-A).

-- Fail fast instead of queueing behind running transactions and blocking every query on orders (rolling deploy).
SET LOCAL lock_timeout = '5s';
-- Held until commit: no write by an old instance lands between the backfill and the CHECKs.
LOCK TABLE orders IN ACCESS EXCLUSIVE MODE;

-- Repeats the V4 backfill for waiting orders written by pre-V4 code during the rollout. Such an order is usually overdue
-- already: the first deadline-job run rejects it and returns its stock.
UPDATE orders
SET accept_due_at = COALESCE(confirmed_at, updated_at) + INTERVAL '5 minutes'
WHERE status = 'PLACED'
  AND stock_state = 'CONFIRMED'
  AND accept_due_at IS NULL;

-- One ALTER: all six are checked in a single scan. A row that breaks one (only hand-made data can) fails the migration.
ALTER TABLE orders
    -- An order waiting for its store has a deadline (the deadline job and the store's list rely on it).
    ADD CONSTRAINT ck_orders_awaiting_due CHECK (status <> 'PLACED' OR stock_state <> 'CONFIRMED'
        OR accept_due_at IS NOT NULL),
    ADD CONSTRAINT ck_orders_accepted_at CHECK (status <> 'ACCEPTED' OR accepted_at IS NOT NULL),
    -- An accept is a decision; kept by the later states.
    ADD CONSTRAINT ck_orders_accept_decided CHECK (accepted_at IS NULL OR decided_at IS NOT NULL),
    -- A rejected order the store could see was decided (by the store or the deadline job) ...
    ADD CONSTRAINT ck_orders_rejected_decided CHECK (status <> 'REJECTED' OR confirmed_at IS NULL
        OR decided_at IS NOT NULL),
    -- ... and carries its reason.
    ADD CONSTRAINT ck_orders_rejected_reason CHECK (status <> 'REJECTED' OR decided_at IS NULL
        OR reject_reason IS NOT NULL),
    ADD CONSTRAINT ck_orders_promised CHECK (promised_ready_at IS NULL OR accepted_at IS NOT NULL);
