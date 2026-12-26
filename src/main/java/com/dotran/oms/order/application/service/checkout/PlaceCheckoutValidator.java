package com.dotran.oms.order.application.service.checkout;

import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.config.CheckoutProperties;
import com.dotran.oms.order.application.support.AddressRules;
import com.dotran.oms.order.application.support.ContractText;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The rules of the PlaceCheckout contract that a readable command can break; each break is an INVALID_REQUEST reason
 * (store- or line-level where it can be placed). Lengths are counted in Unicode code points, as JSON Schema
 * {@code maxLength} does. A SKU that cannot be stored (NUL, an unpaired surrogate, blank, over 100 code points) is
 * reported on its store only, never with its text. A bad delivery field is one checkout-level reason without any text
 * (personal data, BR-ORD-15); a bad note (BR-CRT-09) is one reason on its line, without the note's text. A lineId
 * appears once in the whole command (BR-ORD-14).
 */
@Component
@RequiredArgsConstructor
public class PlaceCheckoutValidator {

    static final int MAX_STORES = 10;
    static final int MAX_LINES = 100;
    static final int MAX_SKU_LENGTH = 100;
    static final int MAX_NOTE_LENGTH = 100;
    static final int MIN_QUANTITY = 1;
    static final int MAX_QUANTITY = 99;
    static final int MAX_RECIPIENT_NAME = 255;
    static final int MAX_PHONE = 32;

    private final CheckoutProperties properties;

    public List<RejectionReason> validate(PlaceCheckoutCmd cmd, Instant now) {
        List<RejectionReason> reasons = new ArrayList<>();
        if (cmd.requestedAt() == null || cmd.requestedAt().isAfter(now.plus(properties.clockSkew()))) {
            reasons.add(RejectionReason.checkout(RejectionCode.INVALID_REQUEST));
        }
        if (!validDelivery(cmd.delivery())) {
            reasons.add(RejectionReason.checkout(RejectionCode.INVALID_REQUEST));
        }
        List<PlaceCheckoutCmd.Store> stores = cmd.stores();
        if (stores == null || stores.isEmpty() || stores.size() > MAX_STORES) {
            reasons.add(RejectionReason.checkout(RejectionCode.INVALID_REQUEST));
            return RejectionReason.normalise(reasons);
        }
        Set<UUID> storeIds = new HashSet<>();
        Set<UUID> lineIds = new HashSet<>();
        for (PlaceCheckoutCmd.Store store : stores) {
            if (store == null || store.storeId() == null) {
                reasons.add(RejectionReason.checkout(RejectionCode.INVALID_REQUEST));
                continue;
            }
            UUID storeId = store.storeId();
            if (!storeIds.add(storeId) || store.merchantId() == null || store.quoteId() == null) {
                reasons.add(RejectionReason.store(RejectionCode.INVALID_REQUEST, storeId));
            }
            validateLines(store, lineIds, reasons);
        }
        return RejectionReason.normalise(reasons);
    }

    private static void validateLines(PlaceCheckoutCmd.Store store, Set<UUID> lineIds, List<RejectionReason> reasons) {
        UUID storeId = store.storeId();
        List<PlaceCheckoutCmd.Line> lines = store.lines();
        if (lines == null || lines.isEmpty() || lines.size() > MAX_LINES) {
            reasons.add(RejectionReason.store(RejectionCode.INVALID_REQUEST, storeId));
            return;
        }
        Set<String> skus = new HashSet<>();
        for (PlaceCheckoutCmd.Line line : lines) {
            if (line == null) {
                reasons.add(RejectionReason.store(RejectionCode.INVALID_REQUEST, storeId));
                continue;
            }
            // Claimed before the SKU check, so a line with a bad SKU still takes its lineId.
            boolean duplicateLineId = line.lineId() != null && !lineIds.add(line.lineId());
            if (!storable(line.sku())) {
                reasons.add(RejectionReason.store(RejectionCode.INVALID_REQUEST, storeId));
                continue;
            }
            boolean duplicateSku = !skus.add(line.sku());
            boolean badQuantity = line.quantity() == null || line.quantity() < MIN_QUANTITY
                    || line.quantity() > MAX_QUANTITY;
            // Absent is fine; one that is there is never blank (cart-service sends a blank note as no note).
            boolean badNote = line.note() != null && !ContractText.valid(line.note(), MAX_NOTE_LENGTH, true);
            if (duplicateLineId || duplicateSku || badQuantity || badNote || line.lineId() == null
                    || line.productId() == null) {
                reasons.add(RejectionReason.line(RejectionCode.INVALID_REQUEST, storeId, line.sku()));
            }
        }
    }

    /**
     * A SKU that a reason may carry: 1–100 code points, not blank, no NUL (Postgres text and JSONB refuse U+0000) and
     * no unpaired surrogate.
     */
    static boolean storable(String sku) {
        return ContractText.valid(sku, MAX_SKU_LENGTH, true);
    }

    private static boolean validDelivery(PlaceCheckoutCmd.Delivery delivery) {
        if (delivery == null || delivery.address() == null) {
            return false;
        }
        return AddressRules.brokenFields(delivery.address()).isEmpty()
                && ContractText.valid(delivery.recipientName(), MAX_RECIPIENT_NAME, true)
                && ContractText.valid(delivery.phone(), MAX_PHONE, true);
    }
}
