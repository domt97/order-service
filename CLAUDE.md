# order-service — Order bounded context

Part of the OMS. System-wide map, rules and other services: **`oms-workspace`**
(https://github.com/domt97/oms-workspace — `CLAUDE.md`, `architecture/`). Read it before any change
that publishes/consumes messages or calls another service. The design of this context is ADR 0007 (checkout placement)
and ADR 0006 (stock commands); the flow is `architecture/flows/checkout-placement.md`.

Cross-repo steps are workspace skills: `change-event`, `change-api`, `add-migration`, `add-aws-resource`. How much review a
change gets: workspace `CLAUDE.md` → *Review policy*. Branches, CI and oms-core releases in full: workspace
`architecture/delivery.md`.

## Owns

**Today: checkout intake and placement, the store's accept/reject, its "preparing" and "ready", and the delivery** (ADR 0007, ADR 0006). Consumes `PlaceCheckout`
(Kafka, listener **off by default**: `app.kafka.place-checkout.enabled`, D1: on only once the go-live gates are built;
missing: cancel of an accepted order, a real delivery partner, the reconciliation of the delivery's cash, the confirmed email and
forgot password (ADR 0007, ADR 0011 part B)), checks every store
with stores-service's internal `order-quote` and its delivery fee with the partner, and answers a failing checkout with `CheckoutRejected` through
`outbox_events` (connector `order-outbox-cdc`, `development` repo). A passing checkout is **placed**: a PENDING
checkout, one order per store (lines, delivery snapshot and fee, the store's name), one `ReserveStock` per order and one daily slot per store, in
one transaction. Inventory's five replies (listeners **on by default**, `app.kafka.stock-replies.enabled`, so a started
saga always ends) decide it: `CheckoutPlaced` with the order
numbers, or `CheckoutRejected` with every reason. A confirmed order then waits for its store (or is auto-accepted):
staff accept or reject it over REST, and a job rejects it after the 5-minute window. Staff then say "preparing" and "ready". The accept orders a
driver from the partner, whose reports end the order (*Delivery*). Five jobs: reserve timeout, the
re-send of open Confirm/Release, the accept deadline, the delivery quote purge, the delivery booking. Customers ask for the delivery fee per store before the checkout
(**off by default**, `app.delivery-quotes.enabled`), read their own orders and cancel one the store has not accepted (*Customer orders*). cart-service ends its wait for an unanswered checkout with the
internal `by-key/expire` (*Checkout expiry*). Planned: cancel of an accepted order, COD reconciliation.
It also keeps a **local projection of stores-service's memberships** (`store_access`, ADR 0008) from
`MerchantMemberChanged` (listener **on by default**, `app.kafka.merchant-members.enabled`); `StoreAccessGuard` reads it
before every store-order call (*Security and store access*).
Postgres DB `orders`, schema `orders` (`order` is a reserved word): `outbox_events` (V1), `checkouts` (V2, widened in
V3), `orders`, `order_lines`, `store_day_counters`, `order_transitions` (V3), the acceptance columns and indexes of
`orders` (V4; their CHECKs V5), `store_access` (V6), `order_transitions.actor_user_id` (V7, nullable: the staff member of a STORE decision),
`order_lines.note` (V8, nullable: the shopper's note on the item, BR-CRT-09), `checkouts.content_hash` and `causation_id`
nullable for EXPIRED only (V9, `ck_checkouts_content`), `delivery_quotes` (V10), `orders.store_name` and the CHECK
on its fee (V11; both are null on older orders), `orders.cancelled_at` and `cancel_reason` (V12), `preparing_at`, `ready_at`, `picked_up_at` and `ended_at` (V13), `deliveries` (V14). Port
**8068**; actuator on the management port **9068**.

### Checkout intake (`PlaceCheckoutService`)
Order of steps, every copy of a command answered the same way (BR-ORD-05):
1. in one short read (`CheckoutTransactions.lookup`, 5 s) the key's stored row for this customer (`checkouts`, unique `(cart_id, cart_version)`) and, when there
   is none, the customer's quotes among the command's `quoteId`s (not validated yet: a malformed `stores` gives fewer ids, never an exception). Same content hash → its
   outcome again (new eventId, same reasons and `checkoutId`); other hash → `CONTENT_MISMATCH` (reply only, no
   `checkoutId`, no row written or changed). An `EXPIRED` row answers `EXPIRED` whatever the content: it never saw one;
2. contract rules (`PlaceCheckoutValidator`) → `INVALID_REQUEST`. Lengths count Unicode code points (as JSON Schema
   `maxLength` does), blank means `Character.isWhitespace`, and no text field may hold NUL or an unpaired surrogate.
   A bad SKU (NUL, surrogate, blank, > 100) is reported on its store, never with its text (JSONB refuses `\u0000`); a
   bad delivery field (caps in BR-ORD-15) is one checkout-level reason, no text; a `lineId` used twice in the command
   is reported on the later line, or only on its store if that line's SKU is bad (BR-ORD-14); a line's `note`
   (BR-CRT-09) is absent or 1–100 code points, not blank, else a reason on its line without its text. It is stored as
   sent (no trim), is part of the content hash **only when there is one** (`ContentHash`: a command without notes hashes
   as before notes existed), and goes to the store's REST answers only;
3. `requestedAt` older than `app.checkout.stale-after` (10 min) → `STALE`;
4. one `order-quote` per store **outside any transaction**, within `quote-budget` (20 s; 503 `ORDER_QUOTE_BUSY` is asked again
   every second while 1 s is left for the call, because a rejection is stored for good) → `QuoteReasonMapper`
   (not ACTIVE → `STORE_INACTIVE`; not open → `STORE_CLOSED`; SUSPENDED → `MERCHANT_SUSPENDED`; found=false or another
   product → `UNKNOWN_SKU`; SKU/product not ACTIVE → `PRODUCT_INACTIVE`; SKU currency ≠ store currency or none →
   `CURRENCY_MISMATCH`; 404/400 → `INVALID_REQUEST` (404 logged at ERROR); 5xx, other 4xx, timeout, unreadable →
   `STORE_UNAVAILABLE`). What placement cannot snapshot is refused here too: no `localDate` → `STORE_CLOSED`; a store
   code not `[A-Z0-9_]{1,20}` (D4, logged at ERROR), a null or negative price or a null product name (Q1) →
   `STORE_UNAVAILABLE`; a currency with no usable minor units (D7) → `CURRENCY_MISMATCH`.
   For each store with an answer and a usable currency, `DeliveryFeeCheck` asks the partner again with the real address, within the same budget (less than
   100 ms left → `STORE_UNAVAILABLE`): no fee, or one in another currency → `DELIVERY_UNAVAILABLE`; not the fee this customer was shown for this merchant and
   store in the last 24 h before `requestedAt` (`valid-for`), or an unknown quote → `DELIVERY_FEE_CHANGED` with the current fee (BR-PRC-03), also when it is
   lower. It is reported with the store's other reasons. What the command says is never taken as a fee;
5. any reason → `CheckoutTransactions.storeOutcome`: `INSERT … ON CONFLICT DO NOTHING` + the reply, one transaction
   (lock 2 s, statement 3 s, transaction 5 s); 0 rows → re-read and back to step 1.
6. no reason → `CheckoutTransactions.place` (transaction 10 s): the PENDING checkout (`reserve_due_at` = now + 150 s),
   the orders, a `ReserveStock` per order, then one slot per store (`store_day_counters`, the quote's `localDate`, D8;
   a cap ≤ 0 means 0, D6) taken last, in store order. A capped store rolls it all back → `DAILY_CAP_REACHED` through
   step 5. A lost insert re-reads the key; a PLACED row answers its copies with `CheckoutPlaced` again, a PENDING one
   with nothing (`IN_PROGRESS`).
Reasons are distinct and sorted (store, SKU, code).

### Delivery quotes (`QuoteDeliveryService`, BR-PRC-03, ADR 0007)
`POST /v1/order/me/delivery-quotes` with `{address, stores[{merchantId, storeId}]}` (1–10 stores, each once; the address limits of
BR-ORD-15 in `AddressRules`, shared with the checkout). The customer is the token's `sub` (`@CurrentCustomer`, always the first parameter). Off by default.
- **Answers, in this order:** 415 `UNSUPPORTED_MEDIA_TYPE`, 413 (`JsonBodyFilter`; without any content type 415 with no code, after 401 and 403); 401; 403 (a `sub` that is no UUID); 400 `VALIDATION_FAILED` (names fields, never values); 503 `CHECKOUT_NOT_OPEN` (switched off);
  503 `DELIVERY_QUOTES_BUSY` + `Retry-After`; 200 `{quotes[]}` in the order asked, `{storeId, quoteId, fee, currency}` or `{storeId, code}`:
  `DELIVERY_UNAVAILABLE` (final: not this merchant's store, no fee in its currency, no delivery there) or `STORE_UNAVAILABLE` (stores-service did not
  answer in time: ask again). 503 `ORDER_BUSY` when the write hits a lock or timeout.
- **Per store:** `order-quote` without SKUs (pick-up address, currency) → `DeliveryPartnerClient` → at the end one transaction (5 s) for all fees, in store
  order. 5 s for all calls together; none starts with less than 1 s left. Whether a store is open is not looked at.
- **`delivery_quotes`: one row per (customer, store, fee, currency)** = "this customer was shown this fee". Asking again with the same fee keeps the id and renews
  `quoted_at` (never backwards); another fee is another row. No address. The purge deletes rows older than `valid-for` + `stale-after` + 50 min (25 h),
  every hour, in batches; whether a quote is valid never depends on it.
- **Two limits per instance:** 1 `order-quote` call at a time (`permits`; stores-service takes 2 per instance, shared with placements) and 10 requests in
  progress (`max-in-progress`, held until the write is done), so quotes at work cannot take the threads of the stores' accept and reject.
  Reading the body comes before both limits; `JsonBodyFilter` stops it at 16 KB (413 `PAYLOAD_TOO_LARGE`, every path).
- **Partner:** the mock (`MockDeliveryPartnerClient`, 25,000 VND flat, `application-mock-delivery.yaml`) exists only with the profile `mock-delivery`. Without it nothing
  has a fee, and the service **does not start** with the delivery quotes or the PlaceCheckout listener switched on (`DeliveryPartnerConfig`).
- **At placement** the fee is asked again and must be the shown one (*Checkout intake*, step 4). The order keeps it (`delivery_fee_*`); `items_total` stays without it.

### Checkout expiry (`ExpireCheckoutService`, ADR 0007)
`POST /internal/v1/order/customers/{customerId}/checkouts/by-key/expire` with `{cartId, cartVersion}`, only for client
`cart-service`; it may be repeated any number of times. 200 `{status, checkoutId, orders[], reasons[]}`, both lists always there:
- **no row for the key** → an `EXPIRED` row, reason `EXPIRED`. Only the key is known, so it has no content hash and no causation id.
  Nothing goes into the outbox: the answer is the reply;
- **a row of this customer** → its stored outcome, nothing written: `PLACED` with `orders` (as in `CheckoutPlaced`), `REJECTED`, `STALE`
  or `EXPIRED` with `reasons` (as in `CheckoutRejected`), or `PENDING` with both empty, the only status that is not final;
- **a row of another customer** → 404 "Checkout not found".

Placement and expiry insert the same unique key, so one wins: expiry waits up to 2 s for an open placement (then 503 `ORDER_BUSY`,
nothing written) and reads its row; a placement that comes second answers `CheckoutRejected{EXPIRED}` and creates no order.
Nothing checks the checkout's age: called too early, it only ends that checkout.

### Stock saga (`StockSagaTransactions`, ADR 0006)
- **One transaction per reply** (10 s): find the order by `(id, merchant_id, store_id)` (else the DLT, nothing written),
  lock the checkout, then its orders in id order, check the reply's lines against the order, move the order out of the
  one state the reply answers, decide the checkout. **Duplicates are recognised by state, never by `causationId`**: a
  repeated or late reply finds the order elsewhere and changes nothing.
- **Decide (D3)**: wait while a reserve is unanswered; all RESERVED → order numbers (`<storeCode>-<yyMMdd>-<seq>`),
  PLACED/CONFIRM_SENT, a Confirm per order, one `CheckoutPlaced`; anything else, or the reserve deadline → REJECTED,
  a Release (`restock = true`) for every held or unanswered order, every slot given back, one `CheckoutRejected`.
  `STALE_COMMAND` → `RESERVE_TIMEOUT`, `ORDER_CLOSED` → `RESERVE_FAILED`.
- **ConfirmationFailed (BR-ORD-16)** → CANCELLED/RELEASE_SENT (`STOCK_NOT_CONFIRMED`), slot back, Release; the checkout
  stays PLACED.
- **Cancelled by the customer before the Confirm was answered** (CANCELLED/CONFIRM_SENT): either answer brings the Release
  (`releaseCancelled`, `CUSTOMER_CANCELLED`): no accept, no second slot, `confirmed_at` stays null. The re-send job works by stock
  state, so it asks until inventory answers. An instance without this code ignores the answer; the next one brings it again.
- **Lock order everywhere**: checkouts → orders (id order) → `deliveries` → `store_day_counters` in `StoreOrder.BY_STORE_ID` order
  (the uuid **string**, which is Postgres's uuid order; `UUID.compareTo` is not). Never take counters in order-id order.
- **Jobs** (`infrastructure/job`, `fixedDelay` 10 s, scheduler pool 6 (one thread per job, the mock partner's included), SKIP LOCKED so instances split the rows):
  `ReserveTimeoutService` (no work for 150 s after start; one checkout per transaction, ≤ 50 per run) and
  `StockCommandResendService` (batches of ≤ 50; re-send interval 150 s doubling to 10 min; ERROR + metric from attempt
  3; never gives up). Both services are **not** `@Transactional`; the run budget (5 s) is checked before each call. A
  row that fails is counted once, skipped for the run and deferred; a failed re-send batch is retried row by row (at
  least one). A connection failure or a failure that names no row stops the run (`jobAborted`). Worst run 100 s / 105 s.
  A poisoned checkout stays PENDING until an operator fixes it (oldest-PENDING gauge, `jobFailure` alert).

### Store accept and reject (BR-ORD-06, BR-ORD-08, BR-ORD-16; decisions Q-A..Q-H)
- **Snapshot at placement** (Q-D): the store's `autoAcceptOrder` (missing → false) and `preparationTimeMinutes`
  (missing or ≤ 0 → none) from the order-quote, in `orders.auto_accept` / `preparation_minutes` (`Acceptance`).
- **Stock confirmed** (`StockSagaTransactions`, CONFIRMED case): auto-accept → ACCEPTED/CONFIRMED in one step
  (`accepted_at` = `decided_at` = `confirmed_at`, one history row SYSTEM/`AUTO_ACCEPT`); otherwise PLACED/CONFIRMED with
  `accept_due_at` = now + `app.acceptance.window` (5 min), no history row. The store sees an order only from here
  (`confirmed_at IS NOT NULL`); `decided_at` is set only on decisions it could see. Nothing goes to inventory: the stock
  was confirmed at placement. `promised_ready_at` = accepted + preparation time, or null.
- **REST** `/v1/order/merchants/{merchantId}/stores/{storeId}/orders` (a user token and the store guard, see
  *Security and store access*): list (`status=PLACED|OPEN|ENDED|ACCEPTED|REJECTED`, `pageSize` 1..50, default 20, opaque `after`
  cursor; PLACED by deadline, OPEN (accepted and not ended) earliest accepted first, the others latest first; ACCEPTED and REJECTED
  stay until no oms-web in use asks for them; a caller who may not act for the store gets 404; an OWNER naming a
  store id its merchant does not have gets an empty list), detail,
  `POST …/{orderId}/accept`, `POST …/{orderId}/reject {reason}` (`OUT_OF_STOCK`, `TOO_BUSY`, `STORE_CLOSING`, `OTHER`,
  Q-B), `POST …/{orderId}/prepare`, `POST …/{orderId}/ready`. Each line carries its `note` (null without one). Apart from that text the
  responses carry no customer or delivery data (Q-E): reads use `StoreOrderViewRepository`, which selects no
  delivery column.
- **Writes** lock the order row by merchant and store (`lockVisible`, FOR UPDATE, lock 2 s, statement 3 s,
  transaction 5 s), decide on it (`Order.acceptCheck` / `rejectCheck`), then make a guarded update that also carries
  the store (`OrderTransition.storeDecision`) and, for accept, `accept_due_at > now`. A repeat of the same decision is
  200 with nothing written (a repeated reject keeps the first code). Accept writes no counter and no message, but the order's `deliveries` row. Reject
  (staff and job share `OrderDecisionTransactions.reject`) → REJECTED/RELEASE_SENT, `release_restock = true` (also for
  OUT_OF_STOCK, Q-H), `release_reason` STORE_REJECTED or ACCEPT_TIMEOUT, the daily slot back, one Release in the outbox;
  the re-send job repeats it. Staff may reject after the deadline until the job has.
- **Preparing and ready** (`AdvanceOrderService`, `Order.preparationCheck`, BR-ORD-06): locked and guarded like an accept, a change of
  `status` and its time only (`preparing_at`, `ready_at`), nothing to inventory. READY also straight from ACCEPTED; a step behind the order
  is 200 with nothing written. `OrderStatus.accepted()` is "accepted, however far it has come": accept answers 200 from there, reject
  `ORDER_ACCEPTED`. A new status after the accept belongs in it, and in the predicate of the OPEN list and its index.
- **`ended_at`** (V13) is written with every end of an order the store could see (`confirmed_at` set), by our clock: the ENDED list shows only
  orders that have it. Every new way to end an order must write it. An order ended by an instance older than V13 misses in that list until
  a migration repeats the backfill, as V14 does.
- **Error codes** (API: renaming one is BREAKING): 409 `ACCEPT_WINDOW_CLOSED` (deadline passed, or rejected for it),
  `ORDER_REJECTED`, `ORDER_ACCEPTED`, `ORDER_NOT_ACCEPTABLE`, `ORDER_NOT_REJECTABLE`, `ORDER_NOT_ACCEPTED` and `ORDER_CANCELLED`
  (preparing, ready); 400 `VALIDATION_FAILED` (every
  400, Spring's own included, is an ErrorResponse whose message never repeats the input); 503 `ORDER_BUSY` +
  `Retry-After: 1` (lock or statement timeout, deadlock); 404 without a code (missing, another merchant's or store's,
  not confirmed, or a store the caller may not act for: one body, "Order not found"); 401 `UNAUTHENTICATED` (no or an
  invalid token) and 503 `AUTH_UNAVAILABLE` (the IdP's keys cannot be loaded) from oms-core's security chains.
  Any other database failure is a 500; so is a pool wait timeout (`CannotCreateTransactionException` is PERSISTENT for
  `DbFailures`). `OrderExceptionHandler` runs before oms-core's advice (`HIGHEST_PRECEDENCE`), 4xx log at INFO.
- **Deadline job** (`AcceptDeadlineJob` → `RejectOverdueOrdersService` → `OrderDecisionTransactions.rejectOneOverdue`):
  one order per transaction (10 s), the order longest overdue, SKIP LOCKED, ≤ 50 per run, 5 s budget, **no startup
  grace** (Q-G: an order whose Confirmed reply is still queued is CONFIRM_SENT, which the job never touches). A failing
  order is counted and excluded for the run but **not deferred** (moving `accept_due_at` would reopen the window): it is
  tried again next run. Kill switch `app.acceptance.job.enabled=false`: runs still refresh the overdue gauge but reject
  nothing (overdue orders keep their stock; the overdue alert fires).
- **V4 and V5**: V4 adds the acceptance columns (nullable, for the rolling deploy), the CHECKs no old row breaks
  (`ck_orders_preparation`, `ck_orders_reject_reason` = the allowed codes, `ck_orders_decided_confirmed`), the backfill
  and the indexes. V5 locks `orders`, repeats the backfill and adds the CHECKs every row meets: a waiting order has
  `accept_due_at` (`ck_orders_awaiting_due`), an ACCEPTED one `accepted_at`, an accepted one `decided_at`, a rejected
  order the store saw `decided_at` and a reason (`ck_orders_rejected_reason`, not V4's code list), `promised_ready_at`
  only on an accepted one. V5 is deployed only when no instance runs pre-V4 code: such an instance's Confirmed update
  fails the first CHECK (not retryable → reply DLT, the confirm re-send tries again). No CHECK names a later status; a seen, undecided CANCELLED order is allowed (cancel, Q-A).
  `Order.acceptCheck` still answers `ACCEPT_WINDOW_CLOSED` for a waiting order without a deadline (fail closed).
- **Cancel of an accepted order (later, Q-A)**: the TRANSITION update keeps `decided_at` with COALESCE, so ACCEPTED → CANCELLED must set it
  explicitly.

### Delivery (`BookDeliveriesService`, `ApplyDeliveryReportService`, BR-FUL-03, ADR 0007)
- **`deliveries`: one row per accepted order**, written in the transaction that accepts it (`DeliveryBookings.accepted`, staff and auto-accept): state
  `BOOK_DUE`, the cash to collect (items + fee). No name, phone or address: the booking call reads them from the order. An order without a
  stored fee (only from before V11) gets no row: ERROR and `order.delivery.fee.missing`, the accept goes through.
  `CANCEL_DUE`, `CANCELLED` and `CANCEL_REFUSED` exist in the CHECK only; nothing writes them yet.
- **Booking job** (every 5 s, `app.delivery`): gauges; then nothing more when it is switched off (`job.enabled`) or no partner is configured; once a minute a row for
  orders in ACCEPTED, PREPARING or READY that have none (accepted by an instance older than V14; ≤ 50, WARN); then one booking after the other until 5 s are used up.
  **Claim** (commit: `attempts + 1`, `next_at` = now + 60 s lease) → **call, without a transaction or connection, ≤ 10 s** → **answer**, which
  counts only while state and `attempts` are those of the claim; a late "booked" only fills an empty `partner_ref`, and a partner number over 100 characters is left out with a WARN. The order id is the partner's
  idempotency key, so a second call after a crash is the same booking. Failed → again after 30 s, doubling to 10 min, never given up, ERROR from the 3rd attempt.
  Refused → `BOOK_REFUSED`, final, ERROR.
- **The store's order view** has `driver`: `SEARCHING` (not booked after 3 attempts or more) or `REFUSED`, only while the order waits for its driver.
- **Reports** (`ApplyDeliveryReportUseCase`: PICKED_UP, DELIVERED with the collected cash, FAILED; no endpoint yet, a real partner's callback will call it).
  The order is locked, then its delivery, and `Order.reportCheck` decides at once: PICKED_UP → DELIVERING, also without "ready"; DELIVERED, also without a pick-up;
  FAILED → DELIVERY_FAILED, a Release with `restock = false` (what comes back is entered by hand, BR-ORD-09), the daily slot stays used.
  The first end counts. A repeat changes nothing; a pick-up after the end only fills `picked_up_at`. The opposite end, or any report on a cancelled order, changes
  no order: `deliveries.problem` and an ERROR. The cash is stored the first time in every case, because a driver holds it.
  A report on an order that is not cancelled makes its delivery `BOOKED`, whatever the job had to do. History actor `PARTNER`, without a user.
- **The mock** (profile `mock-delivery`): takes every booking and reports through the same use case (`MockDeliveryJob`): picked up 30 s after "ready", delivered 60 s
  later. To try the other ways: `app.delivery-partner.mock.available`, `refuse`, `outcome`, `pick-up-without-ready` (`application-mock-delivery.yaml`).

### Customer orders (`CustomerOrderQueryService`, `CancelOrderService`, BR-FUL-02, BR-ORD-09, BR-ORD-16)
- `GET /v1/order/me/orders` (`pageSize` 1..20, default 10, opaque `after`; newest first by `placed_at`, `id`) and
  `GET /v1/order/me/orders/{orderId}`. The customer is the token's `sub`, in every WHERE; another customer's order is the 404 of a
  missing one. Only placed orders (`placed_at IS NOT NULL`): one still being checked or refused belongs to its checkout.
- List and order carry `customerId`, so that the web can drop an answer that belongs to another sign-in.
- Delivery data only on the single order (`CustomerOrderView.delivery` is null in the list, whose SQL selects no delivery
  column). `total` = items + fee, null on orders from before fees were kept. `readyAt`, `pickedUpAt` and `endedAt` are in both.
- `reason` is the `StoreRejectReason` or `CancelReason` code. `cancelled_at` and `cancel_reason` (V12) are written with every
  move to CANCELLED; an order cancelled by an older instance has neither: the view answers its `release_reason` and no time.
- **Cancel**: `POST /v1/order/me/orders/{orderId}/cancel` with `X-Expected-User` (the customer the page shows; 400 without, 409
  `SIGNED_IN_USER_CHANGED` when another is signed in). The order is locked by id and customer (`lockPlaced`), then `Order.cancelCheck`:
  PLACED → `OrderDecisionTransactions.cancel`; CANCELLED → 200, nothing written; 409 `ORDER_ACCEPTED` (accepted or later) or
  `ORDER_REJECTED`. Allowed after the store's deadline too, until the job has rejected the order.
  Stock CONFIRMED → RELEASE_SENT and one Release (restock); CONFIRM_SENT stays and nothing is sent (*Stock saga*): a Release now could
  overtake the Confirm. The daily slot goes back at once in both. `decided_at` stays null: it is the store's decision, and
  `ck_orders_decided_confirmed` refuses it on an order the store never saw. History actor `CUSTOMER`, without a user id.
  The order row lock serialises it with the store, the deadline job and the replies (`CustomerCancelIT` holds each side open).
- `canCancel` = PLACED. It is for the page; the cancel decides on the locked row.

### Security and store access (ADR 0008)
- **Spring Security** through oms-core (`infrastructure/security/SecurityConfig`, `oms.security` in
  `application.yaml`): `/v1` and `/internal` **ENFORCE**, no anonymous, authenticated or role paths. An
  `/internal` path is open only to the services named for it in `app.security.internal-access` (oms-core `InternalAccess`; today
  `by-key/expire` for `cart-service`): a new endpoint or caller is added there first. Every other path is denied, except the API docs with
  `public-docs` (localdev) and actuator health and metrics on the management port. `issuer-uri` and `jwk-set-uri` have no
  default: the service does not start without them. `@CurrentUser UserId` on every store-order handler, `@CurrentCustomer CustomerId` on `/v1/order/me`.
- **Our own token** (`infrastructure/client/ServiceTokenClient`, `app.clients.service-token`): stores-service answers
  `order-quote` only to a service token (audience `oms-internal`) of a client it names. order-service gets one with the
  client-credentials grant (client `order-service`, Basic header) when a quote needs it, keeps it in memory, renews it from
  30 s before its end (at most one try per 5 s after a failure; other callers
  do not wait for it, the renewing one at most 2 s or half its time left) and drops it on a 401. A fetch ends after 2 s as a
  whole, inside `quote-budget`. No token → stores-service is not called → `STORE_UNAVAILABLE`: with the identity provider
  down for longer than the held token lasts (30 s to 5 min), new checkouts are rejected. `OMS_SERVICE_TOKEN_URI` and
  `ORDER_SERVICE_CLIENT_SECRET` have no default outside `localdev`: the service does not start without them. The token goes
  on the order-quote request only, never on the shared `RestClient.Builder`. To run order-service without it, stores-service
  must be on `internal-mode: OPEN` **and** this code reverted: OPEN alone still checks a token that is sent.
- **`StoreAccessGuard`** (`application/service/access`) runs first in every store-order use case, inside its
  transaction and before any order row is locked (reject checks its code first, 400): `StoreAccessRepository.mayAct` =
  the caller's `store_access` row for the merchant is active and covers the store (`all_stores`, or the store in
  `store_ids`). Every role may read, accept, reject, prepare and mark ready (BR-USR-03, BR-USR-06). A refusal is the same 404 as a missing
  order, counted in `order.access.denied` and logged at INFO (merchant and store; the user is in the MDC). It reads
  **without a row lock** (see Pitfalls). Revocation is eventual (U5): a request that passed the guard may finish after
  the member was removed. The merchant's status is not checked: order-service has none, and what a suspended merchant's
  staff may read is open question Q35.
- **Who decided**: every action of staff writes the caller's subject to `order_transitions.actor_user_id`; SYSTEM,
  CUSTOMER and PARTNER rows leave it NULL. `OrderTransition` refuses a user on a non-STORE
  row; `AcceptOrderService`, `AdvanceOrderService`, `RejectOrderService` and `OrderDecisionTransactions.reject` require one on a STORE decision
  and none on a SYSTEM one (the CHECK `ck_order_transitions_actor_user` stays lenient for rolling deploys). It never goes
  into an event, the outbox `correlation_context` or a Kafka header.
- **Actuator** only on the management port (`management.server.port`, 9068), health and metrics only:
  `ManagementPortRequestMatcher` matches when the request's **socket** port (`getLocalPort()`) equals
  `local.management.port`, read per request; never `getServerPort()` (from `Host` / `X-Forwarded-Port`), a literal 9068
  or the configured port. It denies when the management port is unknown or equals `local.server.port`. Spring Boot
  applies this filter chain to the management context, so the permit is required (`ManagementPortIT`).

### Store access projection (ADR 0008)
- **One row per member, never deleted** (`store_access`): `user_id` (IdP subject), `merchant_id`, role, `all_stores`,
  `store_ids` (≤ 100), `active`, `version`. A REMOVED member keeps its row (inactive, no stores): its version is what
  stops an older ACTIVE snapshot (new group, replay, republish) from restoring access.
- **Consumer** (`MerchantMemberChangedConsumer`, group `order-merchant-member-changed`) → `MerchantMemberMapping`
  (JSON types checked, no coercion; ids with `LogSanitizer.isUuid`; record key = memberId) → `MemberSnapshotCmd` (shape:
  ACTIVE OWNER ⇔ `allStores`, then no stores; REMOVED is never refused for its shape and is stored without stores) →
  `StoreAccessService` (one 5 s transaction, lock 2 s, statement 3 s): `INSERT … ON CONFLICT (member_id) DO UPDATE …
  WHERE stored.version < new AND same merchant AND same user`; 0 rows → the row (still locked) is compared: another
  merchant or user → `MemberSnapshotMismatchException` (DLT), else SKIPPED. A second member id for the same (user,
  merchant) → 23505 (DLT).
- **Errors**: contract violations, mismatch and 23505 go to `MerchantMemberChanged.DLT` at once (shared with
  inventory-service; a replay filters on `kafka_dlt-original-consumer-group`). A lock, statement or transaction timeout
  is retried **without limit** on this topic only (a dead-lettered revocation would leave access open); see Pitfalls.
- The member's user id is never put in the MDC (`userId` means the signed-in actor), a log line or an exception message.

### Metrics and alerts
Micrometer, prefix `order.saga.` (the access projection: `order.access.projection.`), on `/actuator/metrics` (port
9068). Tags never carry an id. Security: `order.security.denied{reason}` (MISSING_TOKEN, INVALID_TOKEN, FORBIDDEN,
KEYS_UNAVAILABLE), `security.jwks.fetch.failures` (gauge), `order.access.denied` (guard refusals, no tags), `order.service.token.failures` (failed fetches of our own token), `order.checkout.expired` (keys newly stored as EXPIRED: they had no stored outcome, so their PlaceCheckout is late, lost, failing or in the DLT: check the consumer lag and `PlaceCheckout.DLT`), `order.delivery.quotes{outcome}` (stores answered: QUOTED, DELIVERY_UNAVAILABLE, STORE_UNAVAILABLE), `order.delivery.quotes.busy` (requests refused), `order.delivery.quote.purged`, `order.delivery.quote.purge.failed` (a purge run ended by a failure), `order.delivery.bookings{result}` (the partner's answers: BOOKED, REFUSED, FAILED), `order.delivery.added.late` (rows the booking job added). There is no alert backend yet; define these with it: any `order.service.token.failures`; any record in `MerchantMemberChanged.DLT`;
`order.access.projection.failed` rising for 5 min; member consumer lag > 60 s; oldest-PENDING age (`oldest.pending.age.seconds`, by `created_at`) > 5 min; any
`stock.command.attempts.over3`; a rising `checkout.rejected{code=RESERVE_TIMEOUT}` / `reserve.timeout` rate; most checkouts refused with `checkout.rejected{code=DELIVERY_FEE_CHANGED}` or `DELIVERY_UNAVAILABLE`
(the quotes are off, or a wrong fee setting; `checkout.rejected` counts refusals at intake and after placement, once per code, not the re-sent answers);
`job.failure{kind=PERSISTENT}` > 0; `job.failure{kind=TRANSIENT}` ≥ 6 in 5 min; `job.consecutive.aborts` ≥ 3 (a gauge
reset by a clean run, not a time window: with the database down each aborted run takes ~30 s); any
`counter.giveback.missed`; a rising `order.delivery.quotes{outcome=STORE_UNAVAILABLE}` or `order.delivery.quotes.busy`; `order.delivery.quote.purge.failed` rising in two runs in a row (old quotes are not deleted); `acceptance.oldest.overdue.seconds` > 60 (the deadline job is stuck or switched off, so
stock stays held); `security.jwks.fetch.failures` > 0 for 2 min (every token refused, 503); a spike of
`order.security.denied{reason=INVALID_TOKEN}`; `order.access.denied` rising (members whose access has not arrived,
or a projection that lags). Delivery: any `order.delivery.bookings{result=REFUSED}` (the store must cancel), `order.delivery.booking.attempts.over3`, `order.delivery.problem{kind}`,
`order.delivery.fee.missing`, `order.delivery.report.unknown` or `order.delivery.cash.differs`; `order.delivery.booking.oldest.due.seconds` > 300 (also with the job off or no partner);
`order.delivery.pickup.oldest.waiting.seconds` (since "ready") and `order.delivery.oldest.on.its.way.seconds` above what the partner promises: nobody else can end such an order.
The job alerts apply to `job=accept-deadline` and `job=delivery-booking` too. Counters `acceptance.accepted{actor}` and
`acceptance.rejected{actor,reason}` show the decisions, `customer.cancelled{stock}` the customers' cancels (CONFIRM_SENT: inventory had not answered yet); `order.access.projection.applied` and `.skipped` (after commit)
and `.failed{kind=TRANSIENT|CONNECTION|OTHER}` (each failed delivery attempt) show the projection.

## Layout (`com.dotran.oms.order`)

Hexagonal layout (workspace system rule 3); packages appear with their first class. Use cases and services are grouped
per area (`<area>` = `checkout`, `order`, …) as in stores-service; inventory-service keeps them flat.

| Layer | Package | Contains |
|-------|---------|----------|
| Domain (no Spring) | `domain/model`, `valueobject`, `enums`, `event`, `exception` | Aggregates, value objects, statuses, domain exceptions |
| Application | `application/usecase/<area>`, `service/<area>` | Inbound ports `XxxUseCase`; `@UseCase` services, `@Transactional` here |
| | `application/command`, `dto`, `mapper`, `repository`, `client` | `XxxCmd` in, `XxxDto` out, MapStruct mappers, outbound ports |
| | `application/metrics`, `application/support` | `SagaMetrics`, `CheckoutMetrics`, `MemberProjectionMetrics`, `StoreAccessMetrics`, `DeliveryQuoteMetrics` and `DeliveryMetrics` ports; `DbFailures` (connection failure, transient kind, PII-free cause text), `AddressRules`, `ContractText`, `Pause` |
| | `application/service/access` | `StoreAccessService` (the projection), `StoreAccessGuard` (the access check) |
| Infrastructure | `infrastructure/rest/{api,internal,dto,mapper,exception}` | Controllers (`internal` = `@Hidden`, `/internal/v1/order/...`), `OrderExceptionHandler` (extends oms-core `GlobalExceptionHandler`) |
| | `infrastructure/persistence` | JDBC adapters (`Checkout`, `Order`, `StoreDayCounter`, `OutboxEvent`, `TransactionTimeout`, `StoreAccess`, `DeliveryQuote`, `Delivery` + `PersistenceAdapter`; `JdbcValues`); JPA entities when an aggregate needs them |
| | `infrastructure/message` | Kafka consumers, `KafkaMdc`, external DTOs in `message/dto` (anti-corruption layer) |
| | `infrastructure/job`, `metrics` | `@JobAdapter` scheduled jobs (call a use case, nothing else); `MicrometerSagaMetrics`, `MicrometerCheckoutMetrics`, `MicrometerMemberProjectionMetrics`, `MicrometerStoreAccessMetrics`, `MicrometerDeliveryQuoteMetrics`, `MicrometerDeliveryMetrics` |
| | `infrastructure/security` | `SecurityConfig`, `ManagementPortRequestMatcher`, `MicrometerSecurityDenialListener` |
| | `infrastructure/web` | `JsonBodyFilter` (415 for a body that is not JSON, 413 above 16 KB), `AccessLogFilter` (one line per request; oms-core's request log is off) |
| | `infrastructure/client`, `config` | `StoresOrderQuoteClient`, `ServiceTokenClient`, `MockDeliveryPartnerClient`, `MockDeliveryJob`, `NoDeliveryPartnerClient`; `DeliveryPartnerConfig`, `MockDeliveryJobConfig`, `JsonOnlyConfig`, Kafka error handling, the decoder bean, listener and scheduling config, properties |

## Logging (MDC)

Every log line carries the MDC (`logging.pattern.correlation: "[%X] "`): `requestId` (from `X-Request-Id` or generated,
echoed in the response) and the request values in `app.logging.mdc.fields` (oms-core defaults: `merchantId`,
`storeId`, `productId`, …) plus `orderId` (path, `uuid`). Outbound HTTP
built on the injected `RestClient.Builder` sends the MDC `requestId` as `X-Request-Id` (oms-core 1.2.0
`RequestIdClientConfig`); a third-party client (delivery partner) must use `RestClient.builder()` instead.

## Adding a use case — checklist

1. **Domain**: the rule in the aggregate method; throw a domain exception. No Spring.
2. **Port + command**: `application/usecase/<area>/XxxUseCase`, `application/command/<area>/XxxCmd`.
3. **Service**: `application/service/<area>/XxxService` with `@UseCase` + `@Transactional`. When the service calls
   another service or loops over rows, it is **not** transactional and calls a `XxxTransactions` bean, one bounded
   transaction (`timeout`) per call (`CheckoutTransactions`, `StockSagaTransactions`, `DeliveryBookingTransactions`; `TransactionalAnnotationTest`).
4. **Message out** (event, command or reply): `OutboxEventRepository.saveAll` (`MANDATORY`) in the **same transaction**
   as the state change, never a Kafka producer (workspace system rules 2 and 8). Topic = `eventType`, key =
   `aggregateId`; set exactly one of `customerId` (checkout replies) or `merchantId` (stock commands): V1 CHECK.
   Declare `String TYPE` in `application/event/` (where the workspace facts script looks).
5. **Message in**: a consumer in `infrastructure/message` maps the external DTO to a command and is **idempotent**
   (Debezium delivers at least once).
6. **Errors**: map in `OrderExceptionHandler`; codes listed in this file (`BusinessException.withCode`).
7. **Migration**: `src/main/resources/db/migration/V<next>__<what>.sql` (latest is `V14`). Every
   merchant-owned table carries `merchant_id`, every customer-owned one `customer_id` (workspace system rule 4).
8. **Tests** mirroring the package; native SQL, constraints and transactions get an integration test.

## Tests

- **Unit tests** (`src/test`): JUnit 5 + Mockito, no DB. `CoreProfileConfigTest` guards `profiles.include: core`,
  the name, the port, the Flyway schema, `logServerErrorDetail=false`, no Flyway connection of its own, the pools and
  the actuator exposure; `PlaceCheckoutListenerConfigTest` that the listener is off by default,
  `StockReplyListenerConfigTest` that the reply listeners are on, `MerchantMemberListenerConfigTest` that the member
  listener is on (and WARNs when off). `MemberSnapshotCmdTest`, `MerchantMemberChangedContractTest` (schema samples and
  every mapping rule), `StoreAccessServiceTest`, `MerchantMemberChangedConsumerTest`, `MemberSnapshotErrorHandlingTest`
  (the retry exception of this topic). `StoreOrderControllerTest` is the `@WebMvcTest` slice with both advices (every 400 an ErrorResponse, 409,
  503, no PII in the JSON); it imports the oms-core beans the slice needs (`MdcProperties`,
  `RequestLoggingProperties`) and a user token on every request (`SecurityConfig`, `jwt()`).
  `StoreOrderSecuritySliceTest` (401 without a token or with a service token, the guard's 404 body, unknown paths,
  actuator only on the management port, a spoofed `Host`), `EndpointAccessMatrixTest` (every handler has a decided
  access; it does not prove the guard runs: the service tests and `StoreOrderTenancyIT` do),
  `CheckoutExpiryInternalControllerTest` (`by-key/expire` with the committed client list: 401, 403, every 400 without an echo, the
  JSON, 503),
  `CustomerOrderControllerTest` (whose orders, the cancel's header and codes, 401, 403, every 400 without an echo, no delivery data or note in a log line at TRACE),
  `DeliveryQuoteControllerTest` and `DeliveryQuoteLoggingTest` (no address in an answer or, at TRACE, in a log line; none from the query string), `JsonBodyFilterTest` (type and size),
  `DeliveryFeeCheckTest` (which shown fee counts: age, owner, amount), `QuoteDeliveryServiceTest`,
  `DeliveryPartnerConfigTest` (no start without a partner, the mock's answers), `OrderReportCheckTest` (every report in every status),
  `SecurityConfigPropertiesTest` (the committed `oms.security`: ENFORCE, no open path, and `internal-access`; the integration job is not a
  required check), `ManagementPortRequestMatcherTest`, `StoreAccessGuardTest`. The job services are tested with a moving clock
  (`ReserveTimeoutServiceTest`, `StockCommandResendServiceTest`, `RejectOverdueOrdersServiceTest`, `BookDeliveriesServiceTest`: grace, budget, each
  failure path, the kill switch).
  `StoresOrderQuoteClientTest` runs against a real local JDK `HttpServer` (MockRestServiceServer replaces the request
  factory and cannot prove timeouts). Contract tests validate payloads against `src/contractTest/resources` (copies of
  the workspace schemas, byte-equal: re-copy when a schema changes). Run: `./gradlew test`.
- **Integration tests** (`src/integrationTest`, Gradle suite `integrationTest`, Docker needed): Testcontainers
  `postgres:16-alpine` (`wal_level=logical`), Flyway with the settings of `application.yaml`, the JPA slice
  (`support/PostgresIT`, with the checkout and saga services, the consumers and a stub order-quote client; no Kafka, no
  scheduler: the ITs call the job services). The outbox as Debezium sees it through a `test_decoding` slot
  (`support/WalSlot`); `support/Orders` and `support/Sagas` build placed checkouts and reply records.
  SQL: `StoreAccessSqlIT` (version guard, mismatch, the V6 CHECKs by name, two connections on one row, a lock timeout
  is SQL state 55P03), `CheckoutSqlIT`, `OrderSqlIT`, `StoreOrderViewSqlIT` (keyset pages, EXPLAIN uses the V4 and V13 indexes, after `ANALYZE orders`:
  otherwise the plan depends on autoanalyze timing after TRUNCATE),
  `StoreDayCounterSqlIT`, `OutboxSqlIT`, `FlywayMigrationIT` (the V4, V5 and V7 CHECKs by name, the V8 column, the V9, V10 and V11 CHECKs), `FlywayV5MigrationIT` (V5
  on a V4 database in a scratch schema: backfill, validation, rollback on a broken row), `FlywayV12MigrationIT` (the same for V12 on a V11
  database), `FlywayV13MigrationIT` (V13 on a V12 database), `FlywayV14MigrationIT` (the repeated backfill, the CHECKs), `DeliverySqlIT` (the booking job finds its work through partial indexes, never by a scan of `orders`), `CustomerOrderViewSqlIT` (another customer's order is 404, ties, old rows, the index). Transactions: `CheckoutTransactionIT`,
  `PlacementTransactionIT`, `CheckoutExpiryIT` (the stored outcomes, another customer's key, the races of expiry and placement with
  one side held in an open transaction, the lock timeout, a late command). Flows: `PlaceCheckoutConsumerIT`, `StockReplyConsumersIT`, `MerchantMemberChangedConsumerIT`, `ReserveTimeoutJobIT`,
  `StockCommandResendJobIT`, `StoreOrderIT`, `AcceptDeadlineJobIT`, `CustomerCancelIT` (every state, and each race in both orders with one side held open). Tenancy and access: `StoreOrderTenancyIT` (another merchant, another store, no membership, STAFF of another store,
  REMOVED, OWNER of another merchant: 404, nothing written; a positive control), `StoreAccessGuardConcurrencyIT` (a
  held `store_access` row does not make the guard wait; a committed REMOVED is refused). Two ports:
  `ManagementPortIT` (its context stays open for the whole run: a new job's delay goes into its properties; the whole application on random ports: actuator only on the management port, the chain runs
  there). `DeliveryQuoteIT` (one row per shown fee, parallel requests, the purge
  against a refresh, a store that still accepts while 10 quote requests hang). `DeliveryBookingIT` (lease, crash, retry, two instances, missing rows, no connection held
  during the call) and `DeliveryReportIT` (every order of reports, the Release, the races, the mock, no delivery data in a log line at TRACE). Races:
  `StockSagaConcurrencyIT`, `StoreOrderConcurrencyIT` (repeated 5 times), `BrokenConnectionIT` (the server frozen with
  `PostgresIT.freeze` / `unfreeze` in a statement, at a commit and in both saga jobs). PII: `OrderPiiErrorIT`. Run:
  `./gradlew integrationTest`; CI job `Integration tests` (not a required check yet).

## Git workflow

Branch **from `develop`** and open PRs **into `develop`** (`feature/...`, `fix/...`, `docs/...`).
`master` only receives `develop` through release PRs — never target `master` directly.

## Build & run

oms-core: locally `../oms-core` next to this repo is used as a composite build (`oms-workspace/scripts/sync-repos.sh`);
CI and releases use the pinned `coreVersion` (`gradle.properties`, 1.5.0) from GitHub Packages (ADR 0005). Without
`../oms-core` a local build needs `gpr.user`/`gpr.key` (classic token, `read:packages`) in `~/.gradle/gradle.properties`.
Never merge an `-rc` pin (`core-pin` check). CI reads the package with `GITHUB_TOKEN`: the oms-core package must grant
this repository read access (package settings → *Manage Actions access*).
Infra from the `development` repo (database `orders` from `docker/postgres/init/01-databases.sh`; topics
`PlaceCheckout`, `CheckoutPlaced`, `CheckoutRejected`, the stock commands and the compacted `MerchantMemberChanged` from
`docker/kafka/create-topics.sh`).
`./gradlew bootRun --args='--spring.profiles.active=localdev'` → Swagger at `http://localhost:8068/swagger-ui.html`,
OpenAPI JSON at `/api-docs` (from oms-core's `application-core.yaml`, profile `core`; open with `public-docs` in
localdev only), actuator at `http://localhost:9068/actuator/health`. A run with the delivery quotes or the PlaceCheckout listener on
needs the mock partner too: `localdev,mock-delivery`. Localdev signs in against the `development` repo's
Keycloak (port 8180, realm `oms`); elsewhere `OMS_SECURITY_ISSUER_URI`, `OMS_SECURITY_JWK_SET_URI`, `OMS_SERVICE_TOKEN_URI` and
`ORDER_SERVICE_CLIENT_SECRET` are required.
In Docker: `Dockerfile` copies the jar that `./gradlew bootJar` built; `development`'s `docker/apps.sh up` builds and starts it with the other services
(its `docs/local-apps.md`). A setting with a `localhost` default needs its container address in that repo's `docker-compose.apps.yml`.

## Pitfalls

- **Flyway creates the schema** (`spring.flyway.schemas: orders`), unlike inventory, where it is created by hand.
  `baseline-on-migrate` is deliberately off: with it, a table created in `orders` before the first migration would
  make Flyway skip `V1`.
- The Debezium heartbeat table is created by the connector SQL in `development`, never by Flyway. That SQL's guard must
  check that `V1` is **applied** (a `flyway_schema_history` row with `version = '1'`), not only that the history table
  exists: it exists from the first start, before any migration.
- **The PlaceCheckout listener is off** (`app.kafka.place-checkout.enabled: false`, also gates `PlaceCheckout.DLT`):
  D1, turn it on only for local tests until the go-live gates are built. An accepted order holds its stock sold and
  nothing can cancel it once the store accepted; the app logs a WARN at startup when it is on.
- **Store decisions take one order row, then its `deliveries` row (accept) or one counter (reject)**, and never the checkout: the reply handlers take checkout →
  orders → counters, so there is no cycle. A transaction touches at most one (store, local day) per store
  (`uk_orders_checkout_store`), so store order alone orders the counters.
- **The stock-reply listeners are on** even while PlaceCheckout is off (`app.kafka.stock-replies.enabled`, also gates
  the five reply DLTs): `false` only for a local run without Kafka.
- **Never log the delivery data or a line's note** (BR-ORD-15, BR-CRT-09). The decoder's mapper has `INCLUDE_SOURCE_IN_LOCATION` off and the DLT
  line of a parse error carries exception classes and position only; keep both. `PlaceCheckoutMessage.Delivery` /
  `Address` and their `PlaceCheckoutCmd` twins redact `toString`, as does `DeliverySnapshot`; the seven records with a
  `note` (`PlaceCheckoutMessage.Line`, `PlaceCheckoutCmd.Line`, `OrderLine`, `StoreOrderView.Line`, `CustomerOrderView.Line`, `CustomerOrderResponse.Line`,
  `StoreOrderResponse.Line`) print `note=[redacted]`. The producer listener bean (`KafkaErrorHandlingConfig`) logs a
  failed DLT send without the record. Neither goes into an event or a command to another service.
- **A request body with an address must not reach a log** (BR-ORD-15): oms-core's request log, which
  prints every query and form parameter, is off (`app.logging.http.enabled: false`; `AccessLogFilter` writes method, path, status and time), a content type that is not JSON is refused
  (`JsonBodyFilter`, 415 on every path), every answer is JSON whatever `Accept` asks (`JsonOnlyConfig`; otherwise the error
  handler itself fails and Spring logs the original exception), a parse error does not quote the body (`include-source-in-location: false`), and the use
  case checks the address by hand, because Bean Validation prints rejected values at DEBUG. Keep all five, and no `@Valid` on such a body.
- **Notes and store codes with `_` need every instance on V8 code** before PlaceCheckout is switched on. Older code ignores
  a note without an error and hashes without it: the note is lost, or a copy of the command is answered
  `CONTENT_MISMATCH`. It also refuses `_` when the last stock reply gives the order its number: the reply ends in the DLT
  and the checkout in `RESERVE_TIMEOUT`. A rollback below V8 needs PlaceCheckout off and no PENDING checkout left.
- **`by-key/expire` is called only when every instance is on V9 code**: older code cannot read an EXPIRED row (no content hash), so its
  PlaceCheckout for that key fails and ends in the DLT. cart-service with its job (on by default) is deployed after that; a rollback below V9 needs the
  job off first, and no PlaceCheckout still to come for an expired key.
- **No rollback below the customer's cancel while `SELECT count(*) FROM orders WHERE status = 'CANCELLED' AND stock_state = 'CONFIRM_SENT'`
  is above 0**: older code ignores inventory's answer for such an order, asks for ever and never releases its stock.
  Check again after the last new instance has stopped; if it is above 0, start the new version again until it is 0.
- **PlaceCheckout and the delivery quotes are switched on only when every instance is on V11 code**: older code places an order without looking at the fee.
  Switch on in this order: the PlaceCheckout listener, the quotes, cart-service's checkout; off in the reverse order, the listener only
  once no cart is `CHECKING_OUT` (ADR 0011, *Switches*). With the quotes off and the listener on,
  every checkout without an older quote is refused with `DELIVERY_FEE_CHANGED`. Before a rollback below V11 switch all three off, in that order.
- **Every connection to the database sets `logServerErrorDetail=false`** (BR-ORD-15): pgjdbc otherwise puts the
  server's `Failing row contains (…)` and a failed batch entry's SQL with its values (name, phone, address) into the
  exception text. It is set on the Hikari pool, and Flyway uses that DataSource. A separate Flyway connection
  (`spring.flyway.url`, or `spring.flyway.user` alone, or a `@FlywayDataSource` bean) must set it too.
  `OrderPiiErrorIT` proves it with a positive control. Job logs print `DbFailures.describe` (class names and SQL states
  only), never an exception message.
- **Poll sizing**: `max.poll.records=1` on PlaceCheckout, `5` on the replies and on MerchantMemberChanged; the worst case
  per poll is written next to `app.kafka.place-checkout` (280 s), `app.kafka.stock-replies` (285 s) and
  `app.kafka.merchant-members` (260 s) in `application.yaml`, all < 300 s. Re-check them when a timeout (`socketTimeout` included), the budget, the
  pool size or the pool wait changes.
- **`socketTimeout` 15 s ends a transaction whose network is gone** (the pool, `application.yaml`); no other timeout can, because they ask the
  server to cancel. The record or job run then fails as a connection failure (`DbFailures.isConnectionFailure`): retried without limit, never
  dead-lettered. What happened first is only in Spring's line "Application exception overridden by rollback exception". The lost transaction may have been committed, so every listener stays idempotent; a REST call gets a 500, not `ORDER_BUSY`,
  which promises that nothing was written. Flyway shares the pool: a migration statement that needs longer than 15 s must raise it.
- **MerchantMemberChanged retries timeouts without limit** (`KafkaErrorHandlingConfig.backOffFor`; an exception to
  sa-messaging-events rule 5, this topic only). The listener has one thread, so while one record retries every member
  update of the instance waits: each failed attempt logs a WARN and counts `order.access.projection.failed`. Spring
  reports a lock timeout as `UncategorizedSQLException` (SQL state 55P03), not `CannotAcquireLockException`: classify by
  SQL state (`DbFailures.kind`), never by exception class.
- **`app.kafka.merchant-members.enabled=false` freezes the access projection** (startup WARN): new members are refused
  and removed members keep their access. Never turn it off once the access check is on.
- **Read `store_access` without a row lock** (`StoreAccessRepository.mayAct`): a `FOR SHARE` under staff polling would
  make the consumer's upsert hit its 2 s lock timeout, retried without limit on one thread (every member update of the
  instance would wait).
- **Actuator** (`health,metrics`) is not authenticated: it is reachable only on the management port (9068), which must
  stay off the public network; the gateway never routes `/actuator`. Exposing another endpoint also needs a
  `SecurityConfig` change. Never match the management port by a header, a literal or the configured value
  (`ManagementPortRequestMatcher`).
- `excluded` id sets bind as `CAST(:excluded AS uuid[])` from a `{a,b}` literal (`JdbcValues.uuidArray`); an empty
  set binds `'{}'`.
- **Never lower the pinned loggers** (`logging.level` in `application.yaml`, INFO whatever the root level is):
  `sun.net.www.protocol.http.HttpURLConnection` and `org.springframework.web.client` (request headers, the service token
  with them); `org.springframework.kafka`, `org.apache.kafka`, `org.springframework.messaging` (records and listener
  arguments), `org.springframework.jdbc.core` and `org.postgresql` (bind values), and Spring MVC's, Spring HTTP's, Spring Security's and Tomcat's
  loggers (request bodies): delivery data and notes. The startup
  stops when the JDK `HttpClient`'s own logging is switched on, which no logger level can stop. `SecretLoggingDebugTest`,
  `PlaceCheckoutLoggingTest`, `PlaceCheckoutConsumerIT`; the list itself: `CoreProfileConfigTest`.
- Spring 6.1 `RestClient` has no per-request timeout: `StoresOrderQuoteClient` builds a `SimpleClientHttpRequestFactory`
  per call (connect and read timeouts = min(configured, budget left)) on `builder.clone()`, which keeps the
  X-Request-Id interceptor. Do not switch to `JdkClientHttpRequestFactory`: its timeout ends when the headers arrive,
  so a body that stalls after them blocks the listener without a limit.
- **`PlaceCheckout.DLT` holds the full record, delivery data and notes included** (BR-ORD-15, BR-CRT-09): restrict who can read it and give
  it a retention like the command topic's (open question 17: no alerting or replay tooling on DLTs yet).
- Numbers in `PlaceCheckoutMessage` are `BigDecimal`: a non-whole `cartVersion` goes to the DLT, a non-whole
  `quantity` is `INVALID_REQUEST` (Jackson would otherwise turn 3.7 into 3).
