-- Local projection of stores-service's merchant memberships (event MerchantMemberChanged, ADR 0008): who may act for
-- which merchant and stores. A read model, never the source of truth. One row per member, written only by the consumer;
-- a snapshot is applied only when its version is higher. Rows are never deleted: a REMOVED member keeps its row
-- (active = false) so that an older snapshot read again (new consumer group, replay, republish) cannot restore access.
-- user_id is the IdP subject (BR-USR-07): no email, name or phone.
CREATE TABLE store_access
(
    member_id   UUID         PRIMARY KEY,
    user_id     VARCHAR(255) NOT NULL,
    merchant_id UUID         NOT NULL,
    role        VARCHAR(20)  NOT NULL,
    all_stores  BOOLEAN      NOT NULL,
    store_ids   UUID[]       NOT NULL DEFAULT '{}',
    active      BOOLEAN      NOT NULL,
    version     BIGINT       NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    -- One membership per (user, merchant); also the lookup of the access check.
    CONSTRAINT uk_store_access_user_merchant UNIQUE (user_id, merchant_id),
    CONSTRAINT ck_store_access_role CHECK (role IN ('OWNER', 'MANAGER', 'STAFF')),
    CONSTRAINT ck_store_access_version CHECK (version >= 0),
    -- BR-MER-10: a MANAGER or STAFF member holds at most 100 stores.
    CONSTRAINT ck_store_access_store_count CHECK (cardinality(store_ids) <= 100),
    -- An active OWNER covers all stores, and only an active OWNER does (BR-MER-10).
    CONSTRAINT ck_store_access_owner_all CHECK (NOT active OR all_stores = (role = 'OWNER')),
    CONSTRAINT ck_store_access_all_no_list CHECK (NOT all_stores OR cardinality(store_ids) = 0),
    -- A removed member has no access at all: stored without stores, whatever the snapshot carried.
    CONSTRAINT ck_store_access_removed_empty CHECK (active OR (NOT all_stores AND cardinality(store_ids) = 0))
);
