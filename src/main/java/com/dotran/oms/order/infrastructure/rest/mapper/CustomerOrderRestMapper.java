package com.dotran.oms.order.infrastructure.rest.mapper;

import com.dotran.oms.order.application.dto.order.CustomerOrderPage;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import com.dotran.oms.order.infrastructure.rest.dto.response.CustomerOrderPageResponse;
import com.dotran.oms.order.infrastructure.rest.dto.response.CustomerOrderResponse;

public final class CustomerOrderRestMapper {

    private CustomerOrderRestMapper() {
    }

    public static CustomerOrderResponse toResponse(CustomerOrderView v) {
        return new CustomerOrderResponse(v.id(), v.customerId(), v.orderNumber(), v.checkoutId(), v.merchantId(),
                v.storeId(), v.storeName(), v.status().name(), v.reason(), v.placedAt(), v.acceptDueAt(),
                v.acceptedAt(), v.promisedReadyAt(), v.readyAt(), v.pickedUpAt(),
                v.cancelledAt(), v.endedAt(), v.canCancel(), v.currency(), v.itemsTotal(), v.deliveryFee(),
                v.total(), v.lines().stream().map(l -> new CustomerOrderResponse.Line(l.sku(), l.productName(),
                        l.skuName(), l.quantity(), l.unitPrice(), l.lineTotal(), l.note())).toList(),
                delivery(v.delivery()));
    }

    public static CustomerOrderPageResponse toResponse(CustomerOrderPage page) {
        return new CustomerOrderPageResponse(page.customerId().getValue(),
                page.items().stream().map(CustomerOrderRestMapper::toResponse).toList(),
                CustomerOrderCursorCodec.encode(page.next()), page.serverTime());
    }

    private static CustomerOrderResponse.Delivery delivery(DeliverySnapshot d) {
        return d == null ? null : new CustomerOrderResponse.Delivery(d.recipientName(), d.phone(), d.line1(), d.line2(),
                d.ward(), d.district(), d.city(), d.postalCode(), d.country());
    }
}
