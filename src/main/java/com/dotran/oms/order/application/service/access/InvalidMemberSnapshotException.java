package com.dotran.oms.order.application.service.access;

/**
 * A {@code MerchantMemberChanged} record that breaks the contract: a missing or malformed field, a record key that is not
 * the member id, or an ACTIVE snapshot whose role, {@code allStores} and {@code storeIds} do not fit together. Not
 * retryable: straight to {@code MerchantMemberChanged.DLT}, nothing written. The message names the field or rule only,
 * never a value (the user id included).
 */
public class InvalidMemberSnapshotException extends RuntimeException {

    public InvalidMemberSnapshotException(String message) {
        super(message);
    }
}
