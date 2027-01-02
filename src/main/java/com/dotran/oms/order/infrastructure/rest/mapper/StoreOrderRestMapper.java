package com.dotran.oms.order.infrastructure.rest.mapper;

import com.dotran.oms.order.application.dto.order.StoreOrderPage;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.infrastructure.rest.dto.response.StoreOrderPageResponse;
import com.dotran.oms.order.infrastructure.rest.dto.response.StoreOrderResponse;
import org.springframework.stereotype.Component;

@Component
public class StoreOrderRestMapper {

    public StoreOrderResponse toResponse(StoreOrderView v) {
        return new StoreOrderResponse(v.id(), v.orderNumber(), v.status().name(), v.placedAt(), v.confirmedAt(),
                v.acceptDueAt(), v.acceptedAt(), v.promisedReadyAt(),
                v.preparingAt(), v.readyAt(), v.pickedUpAt(), v.endedAt(),
                v.rejectReason() == null ? null : v.rejectReason().name(),
                v.cancelReason(), v.currency(), v.itemsTotal(),
                v.deliveryFee(), v.driver() == null ? null : v.driver().name(),
                v.lines().stream().map(l -> new StoreOrderResponse.Line(l.sku(), l.productName(),
                        l.skuName(), l.quantity(), l.unitPrice(), l.lineTotal(), l.note())).toList());
    }

    public StoreOrderPageResponse toResponse(StoreOrderPage page) {
        return new StoreOrderPageResponse(page.items().stream().map(this::toResponse).toList(),
                StoreOrderCursorCodec.encode(page.next()), page.serverTime());
    }
}
