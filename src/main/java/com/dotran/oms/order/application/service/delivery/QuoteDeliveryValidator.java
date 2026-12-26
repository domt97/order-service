package com.dotran.oms.order.application.service.delivery;

import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.order.application.command.delivery.QuoteDeliveryCmd;
import com.dotran.oms.order.application.support.AddressRules;
import lombok.experimental.UtilityClass;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The shape of a delivery quote request. By hand, not with Bean Validation: its errors print the rejected value at DEBUG
 * (BR-ORD-15). A message names a field, never its value.
 */
@UtilityClass
class QuoteDeliveryValidator {

    static final int MAX_STORES = 10;

    static void validate(QuoteDeliveryCmd cmd) {
        if (cmd.address() == null) {
            throw new ValidationException("address is required");
        }
        List<String> broken = AddressRules.brokenFields(cmd.address());
        if (!broken.isEmpty()) {
            throw new ValidationException("address is missing a field or breaks a limit: " + String.join(", ", broken));
        }
        if (cmd.stores() == null || cmd.stores().isEmpty() || cmd.stores().size() > MAX_STORES) {
            throw new ValidationException("stores must have 1 to " + MAX_STORES + " entries");
        }
        Set<UUID> seen = new HashSet<>();
        for (QuoteDeliveryCmd.Store store : cmd.stores()) {
            if (store == null || store.merchantId() == null || store.storeId() == null) {
                throw new ValidationException("every store needs a merchantId and a storeId");
            }
            if (!seen.add(store.storeId())) {
                throw new ValidationException("stores must name each store once");
            }
        }
    }
}
