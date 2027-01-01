-- The customer's own orders (BR-FUL-02, BR-ORD-16): when and why an order was cancelled, and the index of the list.

-- Fail fast instead of queueing behind running transactions and blocking every query on orders (rolling deploy).
SET LOCAL lock_timeout = '5s';

ALTER TABLE orders
    ADD COLUMN cancelled_at  TIMESTAMPTZ,
    ADD COLUMN cancel_reason VARCHAR(50),
    ADD CONSTRAINT ck_orders_cancel_reason CHECK (cancel_reason IN ('STOCK_NOT_CONFIRMED', 'CUSTOMER_CANCELLED')),
    -- Both or none, and only on a cancelled order. Not "every cancelled order has them": an instance still on V11 code
    -- cancels without them during the rollout.
    ADD CONSTRAINT ck_orders_cancelled CHECK ((cancelled_at IS NULL) = (cancel_reason IS NULL)
        AND (cancelled_at IS NULL OR status = 'CANCELLED'));

-- Until now only a stock that could not be confirmed cancelled an order (BR-ORD-16).
UPDATE orders o
SET cancelled_at  = COALESCE((SELECT max(t.at) FROM order_transitions t WHERE t.order_id = o.id AND t.to_status = 'CANCELLED'),
                             o.updated_at),
    cancel_reason = 'STOCK_NOT_CONFIRMED'
WHERE o.status = 'CANCELLED';

-- The customer's list (keyset on placed_at DESC, id DESC). An order that was never placed is not in it.
CREATE INDEX ix_orders_customer_placed ON orders (customer_id, placed_at DESC, id DESC)
    WHERE placed_at IS NOT NULL;
