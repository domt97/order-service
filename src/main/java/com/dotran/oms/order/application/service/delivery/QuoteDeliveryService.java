package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.client.OrderQuoteClient;
import com.dotran.oms.order.application.command.delivery.QuoteDeliveryCmd;
import com.dotran.oms.order.application.config.DeliveryQuoteProperties;
import com.dotran.oms.order.application.dto.delivery.StoreDeliveryQuote;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.dotran.oms.order.application.metrics.DeliveryQuoteMetrics;
import com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.ShownFee;
import com.dotran.oms.order.application.usecase.delivery.QuoteDeliveryUseCase;
import com.dotran.oms.order.domain.enums.DeliveryQuoteOutcome;
import com.dotran.oms.order.domain.valueobject.CurrencyRules;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * The delivery fee per store before the checkout (BR-PRC-03, ADR 0007 <i>Delivery quotes</i>). Per store: stores-service's
 * order-quote for the pick-up address and the currency, then the delivery partner; at the end one transaction records the
 * fees shown. Whether a store is open or an item is sold out is not looked at: the cart shows it and the placement
 * refuses it.
 * <p>
 * Two limits per instance. At most {@code max-in-progress} requests, a place kept until the write is done, so that quotes
 * never take all request threads from the stores' accept and reject. And {@code permits} order-quote calls at once, so
 * that quotes leave stores-service room for placements; that limits load, it does not promise a placement a free place.
 * <p>
 * Not {@code @Transactional}: the calls must not hold a connection.
 */
@UseCase
@Slf4j
public class QuoteDeliveryService implements QuoteDeliveryUseCase {

    /** No call starts with less than this left of the budget: it would only end in a timeout. */
    static final Duration MIN_CALL_TIME = Duration.ofSeconds(1);

    private final OrderQuoteClient orderQuoteClient;
    private final DeliveryPartnerClient partner;
    private final DeliveryQuoteTransactions transactions;
    private final DeliveryQuoteProperties properties;
    private final DeliveryQuoteMetrics metrics;
    private final Clock clock;
    private final Semaphore inProgress;
    private final Semaphore calls;

    public QuoteDeliveryService(OrderQuoteClient orderQuoteClient, DeliveryPartnerClient partner,
                                DeliveryQuoteTransactions transactions, DeliveryQuoteProperties properties,
                                DeliveryQuoteMetrics metrics, Clock clock) {
        this.orderQuoteClient = orderQuoteClient;
        this.partner = partner;
        this.transactions = transactions;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
        this.inProgress = new Semaphore(properties.maxInProgress());
        // Fair: requests take turns, one store each.
        this.calls = new Semaphore(properties.permits(), true);
    }

    @Override
    public List<StoreDeliveryQuote> quote(QuoteDeliveryCmd cmd) {
        QuoteDeliveryValidator.validate(cmd);
        if (!properties.enabled()) {
            throw new DeliveryQuotesClosedException();
        }
        if (!inProgress.tryAcquire()) {
            metrics.busy();
            log.warn("Delivery quotes refused: {} requests in progress", properties.maxInProgress());
            throw new DeliveryQuotesBusyException();
        }
        try {
            return answer(cmd);
        } finally {
            inProgress.release();
        }
    }

    private List<StoreDeliveryQuote> answer(QuoteDeliveryCmd cmd) {
        Instant deadline = clock.instant().plus(properties.budget());
        List<Asked> asked = new ArrayList<>();
        for (QuoteDeliveryCmd.Store store : cmd.stores()) {
            asked.add(ask(cmd, store, deadline));
        }
        List<ShownFee> fees = asked.stream().filter(a -> a.fee() != null)
                .map(a -> new ShownFee(a.store().merchantId(), a.store().storeId(), a.fee())).toList();
        Map<UUID, UUID> quoteIds = fees.isEmpty() ? Map.of()
                : transactions.store(cmd.customerId(), fees, clock.instant());

        List<StoreDeliveryQuote> answers = asked.stream().map(a -> a.fee() == null
                ? StoreDeliveryQuote.unavailable(a.store().storeId(), a.outcome())
                : StoreDeliveryQuote.quoted(a.store().storeId(), quoteIds.get(a.store().storeId()), a.fee())).toList();
        answers.forEach(a -> metrics.answered(a.outcome()));
        log.info("Delivery quotes answered: stores={} quoted={} deliveryUnavailable={} storeUnavailable={}",
                answers.size(), count(answers, DeliveryQuoteOutcome.QUOTED),
                count(answers, DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE),
                count(answers, DeliveryQuoteOutcome.STORE_UNAVAILABLE));
        return answers;
    }

    private Asked ask(QuoteDeliveryCmd cmd, QuoteDeliveryCmd.Store store, Instant deadline) {
        QuoteResult result = orderQuote(store, deadline);
        if (result instanceof QuoteResult.NotFound) {
            log.info("Delivery quote: merchantId={} has no storeId={}; DELIVERY_UNAVAILABLE", store.merchantId(),
                    store.storeId());
            return Asked.unavailable(store, DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE);
        }
        if (!(result instanceof QuoteResult.Ok ok)) {
            log.warn("Delivery quote: no order-quote of merchantId={} storeId={} ({}); STORE_UNAVAILABLE",
                    store.merchantId(), store.storeId(), result instanceof QuoteResult.Unavailable unavailable
                            ? unavailable.why() : result.getClass().getSimpleName());
            return Asked.unavailable(store, DeliveryQuoteOutcome.STORE_UNAVAILABLE);
        }
        OrderQuote quote = ok.quote();
        if (CurrencyRules.minorUnits(quote.storeCurrency()).isEmpty()) {
            log.warn("Delivery quote: storeId={} has no usable currency; DELIVERY_UNAVAILABLE", store.storeId());
            return Asked.unavailable(store, DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE);
        }
        Duration left = left(deadline);
        if (left.compareTo(MIN_CALL_TIME) < 0) {
            log.warn("Delivery quote: no time left to ask the partner for storeId={}; STORE_UNAVAILABLE",
                    store.storeId());
            return Asked.unavailable(store, DeliveryQuoteOutcome.STORE_UNAVAILABLE);
        }
        DeliveryPartnerClient.Answer answer =
                partner.quote(quote.storeAddress(), cmd.address(), quote.storeCurrency(), left);
        if (answer instanceof DeliveryPartnerClient.Fee fee && fee.fee().currency().equals(quote.storeCurrency())) {
            return new Asked(store, DeliveryQuoteOutcome.QUOTED, fee.fee());
        }
        log.info("Delivery quote: no fee for storeId={} ({}); DELIVERY_UNAVAILABLE", store.storeId(),
                answer instanceof DeliveryPartnerClient.Unavailable unavailable ? unavailable.why() : "other currency");
        return Asked.unavailable(store, DeliveryQuoteOutcome.DELIVERY_UNAVAILABLE);
    }

    /** Store data only (no SKUs). Waits for its turn, but always leaves a call its second. */
    private QuoteResult orderQuote(QuoteDeliveryCmd.Store store, Instant deadline) {
        Duration wait = left(deadline).minus(MIN_CALL_TIME);
        if (wait.isNegative()) {
            return new QuoteResult.Unavailable("quote budget used up");
        }
        try {
            if (!calls.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS)) {
                return new QuoteResult.Unavailable("no turn within the quote budget");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new QuoteResult.Unavailable("interrupted");
        }
        try {
            Duration left = left(deadline);
            return left.compareTo(MIN_CALL_TIME) < 0 ? new QuoteResult.Unavailable("quote budget used up")
                    : orderQuoteClient.quote(store.merchantId(), store.storeId(), List.of(), left);
        } finally {
            calls.release();
        }
    }

    private Duration left(Instant deadline) {
        return Duration.between(clock.instant(), deadline);
    }

    private static long count(List<StoreDeliveryQuote> answers, DeliveryQuoteOutcome outcome) {
        return answers.stream().filter(a -> a.outcome() == outcome).count();
    }

    private record Asked(QuoteDeliveryCmd.Store store, DeliveryQuoteOutcome outcome, DeliveryFee fee) {

        static Asked unavailable(QuoteDeliveryCmd.Store store, DeliveryQuoteOutcome outcome) {
            return new Asked(store, outcome, null);
        }
    }
}
