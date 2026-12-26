package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.config.DeliveryQuoteProperties;
import com.dotran.oms.order.application.dto.quote.OrderQuote;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository.ShownQuote;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * The delivery fee of one store's order at placement (BR-PRC-03, ADR 0007): the partner is asked again, with the real
 * address, and its fee must be the one the customer was shown. What the client says about a fee is never used: a quote
 * counts only when it is in {@code delivery_quotes} for this customer, merchant and store and was shown at most
 * {@code valid-for} before the customer pressed the button ({@code requestedAt}, so a late message does not make it old).
 * Any other one means "the shown fee is not known", which is answered like a changed fee.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DeliveryFeeCheck {

    private final DeliveryPartnerClient partner;
    private final DeliveryQuoteProperties properties;

    /** The confirmed fee, or the reason there is none. {@link #check} always sets exactly one. */
    public record Result(DeliveryFee fee, RejectionReason reason) {
    }

    /**
     * @param quote    the store's order-quote; its currency has minor units
     * @param shown    this customer's quotes among the command's quote ids
     * @param timeLeft of the quote budget; the partner may not take longer
     */
    public Result check(PlaceCheckoutCmd cmd, PlaceCheckoutCmd.Store store, OrderQuote quote, List<ShownQuote> shown,
                        Duration timeLeft) {
        DeliveryPartnerClient.Answer answer = partner.quote(quote.storeAddress(), cmd.delivery().address(),
                quote.storeCurrency(), timeLeft);
        if (!(answer instanceof DeliveryPartnerClient.Fee current)
                || !current.fee().currency().equals(quote.storeCurrency())) {
            log.info("No delivery fee for storeId={} ({}); DELIVERY_UNAVAILABLE", store.storeId(),
                    answer instanceof DeliveryPartnerClient.Unavailable unavailable ? unavailable.why() : "other currency");
            return new Result(null, RejectionReason.store(RejectionCode.DELIVERY_UNAVAILABLE, store.storeId()));
        }
        ShownQuote match = shown.stream().filter(q -> q.id().equals(store.quoteId())
                && q.merchantId().equals(store.merchantId()) && q.storeId().equals(store.storeId())).findFirst().orElse(null);
        String why = match == null ? "the quote is not known for this customer and store"
                : match.quotedAt().isBefore(cmd.requestedAt().minus(properties.validFor())) ? "the quote is too old"
                : !match.fee().equals(current.fee()) ? "another fee was shown" : null;
        if (why == null) {
            return new Result(current.fee(), null);
        }
        log.info("Delivery fee of storeId={} not confirmed: {} (quoteId={}); DELIVERY_FEE_CHANGED", store.storeId(), why,
                store.quoteId());
        return new Result(null, RejectionReason.feeChanged(store.storeId(), current.fee()));
    }
}
