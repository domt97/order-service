package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.order.application.client.OrderQuoteClient;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.config.CheckoutProperties;
import com.dotran.oms.order.application.config.StockSagaProperties;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.dotran.oms.order.application.event.CheckoutReplyFactory;
import com.dotran.oms.order.application.metrics.SagaMetrics;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository.ShownQuote;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions.Lookup;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions.PlaceResult;
import com.dotran.oms.order.application.support.Pause;
import com.dotran.oms.order.application.usecase.checkout.PlaceCheckoutUseCase;
import com.dotran.oms.order.domain.enums.CheckoutStatus;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.model.Checkout;
import com.dotran.oms.order.domain.valueobject.CurrencyRules;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Checkout intake (ADR 0007), pre-reserve part. Order of the steps:
 * <ol>
 *   <li>the key's stored row (for this customer) answers every copy: same content → its outcome again, other content
 *       → CONTENT_MISMATCH; a key stored as EXPIRED answers EXPIRED whatever the content;</li>
 *   <li>contract rules → INVALID_REQUEST;</li>
 *   <li>no row and requestedAt older than the STALE window → STALE;</li>
 *   <li>one order-quote per store, then the delivery partner (outside any transaction, within the quote budget) →
 *       BR-ORD-02 reasons, and DELIVERY_FEE_CHANGED unless the fee is the one the customer was shown (BR-PRC-03);</li>
 *   <li>any reason → the row and its CheckoutRejected in one transaction; a lost insert re-reads the key;</li>
 *   <li>no reason → placement: the PENDING checkout, one order per store and one ReserveStock each, then the daily
 *       slots, in one transaction; a capped store → REJECTED with DAILY_CAP_REACHED; a lost insert re-reads the key.
 *       Inventory's replies decide the checkout (PLACED or REJECTED) later.</li>
 * </ol>
 * Not {@code @Transactional}: the quote calls must not hold a connection; {@link CheckoutTransactions} writes.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class PlaceCheckoutService implements PlaceCheckoutUseCase {

    /** No call starts with less than this left of the budget. */
    static final Duration MIN_CALL_TIME = Duration.ofMillis(100);
    /** Between two tries while stores-service is busy; as long must be left for the next try. */
    static final Duration BUSY_WAIT = Duration.ofSeconds(1);

    private final CheckoutRepository checkoutRepository;
    private final CheckoutTransactions transactions;
    private final PlaceCheckoutValidator validator;
    private final QuoteReasonMapper quoteReasonMapper;
    private final DeliveryFeeCheck deliveryFeeCheck;
    private final OrderQuoteClient orderQuoteClient;
    private final CheckoutReplyFactory replies;
    private final PlacementPlanner planner;
    private final SagaMetrics metrics;
    private final CheckoutProperties properties;
    private final StockSagaProperties stockProperties;
    private final Clock clock;
    private final Pause pause;

    @Override
    public PlaceCheckoutOutcome place(PlaceCheckoutCmd cmd) {
        Instant now = clock.instant();
        String hash = ContentHash.of(cmd);

        Lookup lookup = transactions.lookup(cmd.cartId(), cmd.cartVersion(), cmd.customerId(), quoteIds(cmd));
        if (lookup.checkout().isPresent()) {
            return resolveExisting(lookup.checkout().get(), cmd, hash);
        }

        List<RejectionReason> reasons = validator.validate(cmd, now);
        CheckoutStatus status = CheckoutStatus.REJECTED;
        if (reasons.isEmpty() && cmd.requestedAt().isBefore(now.minus(properties.staleAfter()))) {
            status = CheckoutStatus.STALE;
            reasons = List.of(RejectionReason.checkout(RejectionCode.STALE));
        }
        if (reasons.isEmpty()) {
            Quoted quoted = quoteAll(cmd, lookup.shown());
            reasons = quoted.reasons();
            if (reasons.isEmpty()) {
                try {
                    return startPlacement(cmd, hash, quoted, now);
                } catch (DailyCapReached e) {
                    reasons = e.storeIds().stream()
                            .map(store -> RejectionReason.store(RejectionCode.DAILY_CAP_REACHED, store)).toList();
                }
            }
        }

        Checkout candidate = Checkout.rejected(status, cmd.customerId(), cmd.cartId(), cmd.cartVersion(), hash,
                reasons, cmd.eventId(), cmd.requestedAt(), now);
        if (transactions.storeOutcome(candidate, replies.rejected(cmd, candidate.id(), candidate.reasons(), now))) {
            candidate.reasons().stream().map(RejectionReason::code).distinct().forEach(metrics::rejected);
            log.info("Checkout rejected: cartId={} cartVersion={} checkoutId={} status={} codes={}",
                    cmd.cartId().getValue(), cmd.cartVersion(), candidate.id().getValue(), status,
                    candidate.reasons().stream().map(r -> r.code().name()).distinct().toList());
            return PlaceCheckoutOutcome.REJECTED_STORED;
        }
        // Another copy stored the key first (or the key is another customer's): re-read for this customer.
        return checkoutRepository.findByKey(cmd.cartId(), cmd.cartVersion(), cmd.customerId())
                .map(row -> resolveExisting(row, cmd, hash))
                .orElseGet(() -> contentMismatch(cmd));
    }

    /**
     * The command is not validated yet: a shape the validator refuses gives fewer or no ids here, never an exception, which
     * would dead-letter a command that must be answered INVALID_REQUEST.
     */
    private static Set<UUID> quoteIds(PlaceCheckoutCmd cmd) {
        if (cmd.stores() == null || cmd.stores().size() > PlaceCheckoutValidator.MAX_STORES) {
            return Set.of();
        }
        return cmd.stores().stream().filter(Objects::nonNull).map(PlaceCheckoutCmd.Store::quoteId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
    }

    private PlaceCheckoutOutcome startPlacement(PlaceCheckoutCmd cmd, String hash, Quoted quoted, Instant now) {
        Checkout pending = Checkout.pending(cmd.customerId(), cmd.cartId(), cmd.cartVersion(), hash, cmd.eventId(),
                cmd.requestedAt(), now, now.plus(stockProperties.reserveTimeout()));
        PlaceResult result = transactions.place(planner.plan(pending, cmd, quoted.quotes(), quoted.fees(), now), now);
        if (result == PlaceResult.PLACEMENT_STARTED) {
            log.info("Checkout placement started: cartId={} cartVersion={} checkoutId={} stores={}",
                    cmd.cartId().getValue(), cmd.cartVersion(), pending.id().getValue(), cmd.stores().size());
            return PlaceCheckoutOutcome.PLACEMENT_STARTED;
        }
        // Another copy stored the key first (or the key is another customer's): re-read for this customer.
        return checkoutRepository.findByKey(cmd.cartId(), cmd.cartVersion(), cmd.customerId())
                .map(row -> resolveExisting(row, cmd, hash))
                .orElseGet(() -> contentMismatch(cmd));
    }

    private PlaceCheckoutOutcome resolveExisting(Checkout row, PlaceCheckoutCmd cmd, String hash) {
        if (!row.answers(hash)) {
            return contentMismatch(cmd);
        }
        if (row.isPlaced()) {
            transactions.republishPlaced(row, cmd.eventId(), clock.instant());
            log.info("CheckoutPlaced sent again: cartId={} cartVersion={} checkoutId={}",
                    cmd.cartId().getValue(), cmd.cartVersion(), row.id().getValue());
            return PlaceCheckoutOutcome.REPUBLISHED;
        }
        if (!row.answersWithRejection()) {
            // PENDING: inventory's replies (or the reserve timeout) decide it and send the reply then.
            log.info("Checkout key already {}: cartId={} cartVersion={} checkoutId={}; nothing sent",
                    row.status(), cmd.cartId().getValue(), cmd.cartVersion(), row.id().getValue());
            return PlaceCheckoutOutcome.IN_PROGRESS;
        }
        transactions.publish(replies.rejected(cmd, row.id(), row.reasons(), clock.instant()));
        log.info("Checkout outcome sent again: cartId={} cartVersion={} checkoutId={} status={}",
                cmd.cartId().getValue(), cmd.cartVersion(), row.id().getValue(), row.status());
        return PlaceCheckoutOutcome.REPUBLISHED;
    }

    private PlaceCheckoutOutcome contentMismatch(PlaceCheckoutCmd cmd) {
        transactions.publish(replies.contentMismatch(cmd, clock.instant()));
        log.warn("Checkout key reused with other content: cartId={} cartVersion={}; CONTENT_MISMATCH sent",
                cmd.cartId().getValue(), cmd.cartVersion());
        return PlaceCheckoutOutcome.CONTENT_MISMATCH;
    }

    /** Every store's reasons, and the quotes that answered Ok with their delivery fees (placement snapshots both). */
    private Quoted quoteAll(PlaceCheckoutCmd cmd, List<ShownQuote> shown) {
        Instant deadline = clock.instant().plus(properties.quoteBudget());
        List<RejectionReason> reasons = new ArrayList<>();
        Map<UUID, OrderQuote> quotes = new HashMap<>();
        Map<UUID, DeliveryFee> fees = new HashMap<>();
        for (PlaceCheckoutCmd.Store store : cmd.stores()) {
            QuoteResult result = quote(store, deadline);
            if (result instanceof QuoteResult.NotFound) {
                // Stores are never deleted: the command carries a wrong merchant/store pair (integration.md: alert).
                log.error("order-quote 404: merchantId={} storeId={} not found for this merchant; INVALID_REQUEST",
                        store.merchantId(), store.storeId());
            } else if (result instanceof QuoteResult.Unavailable unavailable) {
                log.warn("order-quote unavailable: merchantId={} storeId={} ({}); STORE_UNAVAILABLE",
                        store.merchantId(), store.storeId(), unavailable.why());
            } else if (result instanceof QuoteResult.Busy) {
                log.warn("order-quote busy until the quote budget ended: merchantId={} storeId={}; STORE_UNAVAILABLE",
                        store.merchantId(), store.storeId());
            }
            if (result instanceof QuoteResult.Ok ok) {
                quotes.put(store.storeId(), ok.quote());
                DeliveryFeeCheck.Result fee = deliveryFee(cmd, store, ok.quote(), shown, deadline);
                if (fee.fee() != null) {
                    fees.put(store.storeId(), fee.fee());
                }
                if (fee.reason() != null) {
                    reasons.add(fee.reason());
                }
            }
            reasons.addAll(quoteReasonMapper.reasons(store, result));
        }
        return new Quoted(RejectionReason.normalise(reasons), quotes, fees);
    }

    /** The fee, or why there is none. Neither for a store without a usable currency: its lines carry the reason already. */
    private DeliveryFeeCheck.Result deliveryFee(PlaceCheckoutCmd cmd, PlaceCheckoutCmd.Store store, OrderQuote quote,
                                                List<ShownQuote> shown, Instant deadline) {
        if (CurrencyRules.minorUnits(quote.storeCurrency()).isEmpty()) {
            return new DeliveryFeeCheck.Result(null, null);
        }
        Duration left = left(deadline);
        if (left.compareTo(MIN_CALL_TIME) < 0) {
            log.warn("No time left to ask the delivery partner: storeId={}; STORE_UNAVAILABLE", store.storeId());
            return new DeliveryFeeCheck.Result(null,
                    RejectionReason.store(RejectionCode.STORE_UNAVAILABLE, store.storeId()));
        }
        return deliveryFeeCheck.check(cmd, store, quote, shown, left);
    }

    /**
     * A busy stores-service is asked again every second while the budget lasts: a rejection is stored for good, and the
     * place is free again within moments. Every other failure is final here (the client has tried twice).
     */
    private QuoteResult quote(PlaceCheckoutCmd.Store store, Instant deadline) {
        List<String> skus = store.lines().stream().map(PlaceCheckoutCmd.Line::sku).toList();
        QuoteResult result = left(deadline).compareTo(MIN_CALL_TIME) < 0
                ? new QuoteResult.Unavailable("quote budget used up")
                : orderQuoteClient.quote(store.merchantId(), store.storeId(), skus, left(deadline));
        while (result instanceof QuoteResult.Busy && left(deadline).compareTo(BUSY_WAIT.multipliedBy(2)) >= 0) {
            try {
                pause.pause(BUSY_WAIT);
            } catch (InterruptedException e) {
                // Shutting down: no outcome is stored, the message comes again.
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while order-quote was busy");
            }
            result = orderQuoteClient.quote(store.merchantId(), store.storeId(), skus, left(deadline));
        }
        return result;
    }

    private Duration left(Instant deadline) {
        return Duration.between(clock.instant(), deadline);
    }

    private record Quoted(List<RejectionReason> reasons, Map<UUID, OrderQuote> quotes, Map<UUID, DeliveryFee> fees) {
    }
}
