-- The delivery of an accepted order: its booking with the partner and what the partner reported (BR-FUL-03, ADR 0007).
-- One row per order, written with the accept. An order accepted by an instance without this table gets its row from the
-- booking job. The recipient's name, phone and address stay on the order (BR-ORD-15).

-- Fail fast instead of queueing behind running transactions and blocking every query on orders (rolling deploy).
SET LOCAL lock_timeout = '5s';
-- Held until commit. The foreign key alone would let others keep row locks that the backfill below then waits for.
LOCK TABLE orders IN ACCESS EXCLUSIVE MODE;

CREATE TABLE deliveries (
    order_id       UUID           NOT NULL,
    merchant_id    UUID           NOT NULL,
    state          VARCHAR(20)    NOT NULL,
    -- What the driver has to collect: items and delivery fee, as the customer was told.
    cash_amount    NUMERIC(19, 4) NOT NULL,
    currency       CHAR(3)        NOT NULL,
    partner_ref    VARCHAR(100),
    -- Calls begun for the current state. An answer counts only while this is the number its call began with.
    attempts       INT            NOT NULL DEFAULT 0,
    -- When the booking job looks at the row again: the next try, or the end of the lease of a running call.
    next_at        TIMESTAMPTZ,
    booked_at      TIMESTAMPTZ,
    -- As the partner reported it, also when the order was cancelled or had failed: a driver holds this money.
    cash_collected NUMERIC(19, 4),
    -- A report that fits no state of the order. Somebody has to look at it.
    problem        VARCHAR(30),
    problem_at     TIMESTAMPTZ,
    created_at     TIMESTAMPTZ    NOT NULL,
    updated_at     TIMESTAMPTZ    NOT NULL,
    CONSTRAINT pk_deliveries PRIMARY KEY (order_id),
    -- With the merchant: a report takes it from here to find the order.
    CONSTRAINT fk_deliveries_order FOREIGN KEY (order_id, merchant_id) REFERENCES orders (id, merchant_id),
    -- CANCEL_DUE, CANCELLED and CANCEL_REFUSED are written by nothing yet: they come with the store's cancel.
    CONSTRAINT ck_deliveries_state CHECK (state IN ('BOOK_DUE', 'BOOKED', 'BOOK_REFUSED', 'CANCEL_DUE', 'CANCELLED',
                                                    'CANCEL_REFUSED')),
    CONSTRAINT ck_deliveries_next CHECK ((state IN ('BOOK_DUE', 'CANCEL_DUE')) = (next_at IS NOT NULL)),
    CONSTRAINT ck_deliveries_cash CHECK (cash_amount >= 0 AND cash_collected >= 0),
    CONSTRAINT ck_deliveries_attempts CHECK (attempts >= 0),
    CONSTRAINT ck_deliveries_problem CHECK (problem IN ('CONTRADICTING_REPORT', 'REPORT_AFTER_CANCEL')),
    CONSTRAINT ck_deliveries_problem_at CHECK ((problem IS NULL) = (problem_at IS NULL))
);

-- The booking job's next row.
CREATE INDEX ix_deliveries_next ON deliveries (next_at) WHERE next_at IS NOT NULL;

-- Again as in V13: an instance on older code may have ended orders since without the time.
UPDATE orders
SET ended_at = COALESCE(cancelled_at, decided_at, updated_at)
WHERE status IN ('REJECTED', 'CANCELLED')
  AND confirmed_at IS NOT NULL
  AND ended_at IS NULL;
