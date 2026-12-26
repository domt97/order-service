-- Delivery fees shown to customers (BR-PRC-03, ADR 0007). One row = this customer was shown this fee for this store; its
-- id is the quoteId the checkout sends back. Asking again with an unchanged fee keeps the row and renews quoted_at.
-- No address (BR-ORD-15). Rows older than a day or so are purged by a job.
CREATE TABLE delivery_quotes
(
    id          UUID           PRIMARY KEY,
    customer_id UUID           NOT NULL,
    merchant_id UUID           NOT NULL,
    store_id    UUID           NOT NULL,
    fee         NUMERIC(19, 4) NOT NULL,
    currency    CHAR(3)        NOT NULL,
    quoted_at   TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uk_delivery_quotes_shown_fee UNIQUE (customer_id, store_id, fee, currency),
    CONSTRAINT ck_delivery_quotes_fee CHECK (fee >= 0)
);

-- The purge.
CREATE INDEX ix_delivery_quotes_quoted_at ON delivery_quotes (quoted_at);
