package com.dotran.oms.order.application.dto.quote;

/**
 * Where a delivery is picked up: the store's address in its order-quote. Every field may be null. Not redacted in
 * {@code toString}, unlike a customer's address: every shopper sees it on the store's page.
 */
public record StoreAddress(String line1, String line2, String ward, String district, String province, String city,
                           String country, String postalCode) {
}
