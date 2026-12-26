package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.order.application.command.checkout.ExpireCheckoutCmd;
import com.dotran.oms.order.application.dto.checkout.CheckoutOutcome;
import com.dotran.oms.order.application.metrics.CheckoutMetrics;
import com.dotran.oms.order.application.repository.CheckoutRepository;
import com.dotran.oms.order.application.repository.OrderRepository;
import com.dotran.oms.order.application.usecase.checkout.ExpireCheckoutUseCase;
import com.dotran.oms.order.domain.model.Checkout;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * by-key/expire (ADR 0007). Placement and expiry insert the same unique key, so one of them wins: a placement that
 * commits first is read back here, and one that comes second finds EXPIRED and answers with it
 * ({@link PlaceCheckoutService}). Nothing checks how old the checkout is: called too early, it only ends the checkout, and
 * the shopper's cart opens again. Not {@code @Transactional}: the insert is one bounded transaction of its own
 * ({@link CheckoutTransactions}), and what another transaction just committed is read after it. The reads have no lock or
 * statement timeout of their own, as in {@link PlaceCheckoutService}: no row lock blocks them, only a migration's table lock.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class ExpireCheckoutService implements ExpireCheckoutUseCase {

    private final CheckoutRepository checkoutRepository;
    private final OrderRepository orderRepository;
    private final CheckoutTransactions transactions;
    private final CheckoutMetrics metrics;
    private final Clock clock;

    @Override
    public CheckoutOutcome expire(ExpireCheckoutCmd cmd) {
        Optional<Checkout> existing = find(cmd);
        if (existing.isEmpty()) {
            Checkout expired = Checkout.expired(cmd.customerId(), cmd.cartId(), cmd.cartVersion(), clock.instant());
            if (transactions.storeExpired(expired)) {
                metrics.expired();
                return outcome(expired, true);
            }
            // The key got a row meanwhile, or it is another customer's: read again for this customer.
            existing = find(cmd);
        }
        return outcome(existing.orElseThrow(() -> new NotFoundException("Checkout not found")), false);
    }

    private Optional<Checkout> find(ExpireCheckoutCmd cmd) {
        return checkoutRepository.findByKey(cmd.cartId(), cmd.cartVersion(), cmd.customerId());
    }

    private CheckoutOutcome outcome(Checkout c, boolean stored) {
        List<CheckoutOutcome.PlacedOrder> orders = !c.isPlaced() ? List.of()
                : orderRepository.findByCheckout(c.id(), c.customerId()).stream()
                .map(o -> new CheckoutOutcome.PlacedOrder(o.id().getValue(), o.merchantId().getValue(),
                        o.storeId().getValue(), o.orderNumber())).toList();
        log.info("Checkout expire asked: cartId={} cartVersion={} checkoutId={} status={} newlyExpired={}",
                c.cartId().getValue(), c.cartVersion(), c.id().getValue(), c.status(), stored);
        return new CheckoutOutcome(c.status(), c.id(), orders, c.answersWithRejection() ? c.reasons() : List.of());
    }
}
