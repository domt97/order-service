-- The shopper's note on an item, read by the store's staff (BR-CRT-09). NULL without one, and for every existing row.
-- 100 characters, as the PlaceCheckout contract allows (VARCHAR counts code points, as the contract does); the command is
-- checked before anything is stored, so no CHECK here. It may hold personal data: never logged, never in an event.
-- Expand step: the line insert names its columns, so instances without this column keep working during a rolling deploy.

-- Fail fast instead of queueing behind running transactions and blocking every query on order_lines.
SET LOCAL lock_timeout = '5s';

ALTER TABLE order_lines ADD COLUMN note VARCHAR(100) NULL;
