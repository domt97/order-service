package com.dotran.oms.order.application.service.access;

/**
 * A snapshot whose member is already stored for another merchant or another user. The contract says both never change
 * for a member, so the record is poison: not retryable, straight to {@code MerchantMemberChanged.DLT}, nothing written.
 * The message carries no id or user id.
 */
public class MemberSnapshotMismatchException extends RuntimeException {

    public MemberSnapshotMismatchException() {
        super("member already stored for another merchant or user");
    }
}
