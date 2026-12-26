-- The delivery fee an order was placed with (BR-PRC-03) and the store's name at that moment, for the customer's order list.
-- Both columns of the fee are there since V3 and still NULL in every row (no version before this one writes them), so the
-- CHECK holds. store_name stays NULL for the orders that exist already.
-- Expand step: an instance of the version before this one goes on inserting orders without a fee and a name.

-- Fail fast instead of queueing behind running transactions and blocking every query on orders. The CHECK reads the table once.
SET LOCAL lock_timeout = '5s';

ALTER TABLE orders
    ADD COLUMN store_name VARCHAR(255),
    ADD CONSTRAINT ck_orders_delivery_fee
        CHECK ((delivery_fee_amount IS NULL) = (delivery_fee_currency IS NULL) AND (delivery_fee_amount IS NULL OR delivery_fee_amount >= 0));
