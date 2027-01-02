package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.dto.order.CustomerOrderCursor;
import com.dotran.oms.order.application.dto.order.CustomerOrderView;
import com.dotran.oms.order.application.repository.CustomerOrderViewRepository;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.dotran.oms.order.infrastructure.persistence.JdbcValues.instant;
import static com.dotran.oms.order.infrastructure.persistence.JdbcValues.offset;
import static com.dotran.oms.order.infrastructure.persistence.JdbcValues.uuidArray;

/**
 * The customer's read side with plain JDBC. Every query filters by customer and needs {@code placed_at IS NOT NULL}, the
 * predicate of {@code ix_orders_customer_placed} (V12). Only the single order selects delivery columns. First and next
 * page are separate statements, as in {@link StoreOrderViewPersistenceAdapter}.
 */
@PersistenceAdapter
@RequiredArgsConstructor
public class CustomerOrderViewPersistenceAdapter implements CustomerOrderViewRepository {

    // release_reason: an order cancelled by an instance still on V11 code has no cancel_reason.
    private static final String COLUMNS = """
            id, customer_id, checkout_id, merchant_id, store_id, store_name, order_number, status,
            COALESCE(reject_reason, cancel_reason, CASE WHEN status = 'CANCELLED' THEN release_reason END) AS reason,
            placed_at, accept_due_at, accepted_at, promised_ready_at, ready_at, picked_up_at, cancelled_at,
            ended_at, currency, items_total, delivery_fee_amount
            """;
    private static final String DELIVERY = """
            , recipient_name, phone, line1, line2, ward, district, city, postal_code, country
            """;
    private static final String SCOPE = """
            FROM orders WHERE customer_id = :customerId AND placed_at IS NOT NULL
            """;
    private static final String FIND = "SELECT " + COLUMNS + DELIVERY + SCOPE + " AND id = :id";
    private static final String FIRST = "SELECT " + COLUMNS + SCOPE + "ORDER BY placed_at DESC, id DESC LIMIT :limit";
    static final String NEXT = "SELECT " + COLUMNS + SCOPE + """
              AND (placed_at, id) < (CAST(:afterKey AS timestamptz), CAST(:afterId AS uuid))
            ORDER BY placed_at DESC, id DESC LIMIT :limit
            """;
    private static final String LINES = """
            SELECT order_id, sku, product_name, sku_name, quantity, unit_price, line_total, note
            FROM order_lines WHERE order_id = ANY (CAST(:ids AS uuid[]))
            ORDER BY order_id, sku
            """;

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    public Optional<CustomerOrderView> find(CustomerId customerId, OrderId orderId) {
        List<Row> rows = jdbc.query(FIND, new MapSqlParameterSource("customerId", customerId.getValue())
                .addValue("id", orderId.getValue()), (rs, i) -> new Row(row(rs), delivery(rs)));
        return withLines(rows).stream().findFirst();
    }

    @Override
    public List<CustomerOrderView> list(CustomerId customerId, CustomerOrderCursor after, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource("customerId", customerId.getValue())
                .addValue("limit", limit);
        if (after != null) {
            params.addValue("afterKey", offset(after.placedAt())).addValue("afterId", after.id());
        }
        return withLines(jdbc.query(after == null ? FIRST : NEXT, params, (rs, i) -> new Row(row(rs), null)));
    }

    /** One query for the lines of all the rows, attached in the rows' order. */
    private List<CustomerOrderView> withLines(List<Row> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<CustomerOrderView.Line>> lines = new LinkedHashMap<>();
        rows.forEach(r -> lines.put(r.order().id(), new ArrayList<>()));
        jdbc.query(LINES, new MapSqlParameterSource("ids", uuidArray(lines.keySet())), rs -> {
            lines.get(rs.getObject("order_id", UUID.class)).add(new CustomerOrderView.Line(rs.getString("sku"),
                    rs.getString("product_name"), rs.getString("sku_name"), rs.getInt("quantity"),
                    rs.getBigDecimal("unit_price"), rs.getBigDecimal("line_total"), rs.getString("note")));
        });
        return rows.stream().map(r -> r.complete(lines.get(r.order().id()))).toList();
    }

    private static CustomerOrderView row(ResultSet rs) throws SQLException {
        return new CustomerOrderView(rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getObject("checkout_id", UUID.class), rs.getObject("merchant_id", UUID.class),
                rs.getObject("store_id", UUID.class), rs.getString("store_name"), rs.getString("order_number"),
                OrderStatus.valueOf(rs.getString("status")), rs.getString("reason"),
                instant(rs.getObject("placed_at", OffsetDateTime.class)),
                instant(rs.getObject("accept_due_at", OffsetDateTime.class)),
                instant(rs.getObject("accepted_at", OffsetDateTime.class)),
                instant(rs.getObject("promised_ready_at", OffsetDateTime.class)),
                instant(rs.getObject("ready_at", OffsetDateTime.class)),
                instant(rs.getObject("picked_up_at", OffsetDateTime.class)),
                instant(rs.getObject("cancelled_at", OffsetDateTime.class)),
                instant(rs.getObject("ended_at", OffsetDateTime.class)),
                rs.getString("currency"), rs.getBigDecimal("items_total"), rs.getBigDecimal("delivery_fee_amount"),
                null, List.of());
    }

    private static DeliverySnapshot delivery(ResultSet rs) throws SQLException {
        return new DeliverySnapshot(rs.getString("recipient_name"), rs.getString("phone"), rs.getString("line1"),
                rs.getString("line2"), rs.getString("ward"), rs.getString("district"), rs.getString("city"),
                rs.getString("postal_code"), rs.getString("country"));
    }

    private record Row(CustomerOrderView order, DeliverySnapshot delivery) {

        CustomerOrderView complete(List<CustomerOrderView.Line> lines) {
            return new CustomerOrderView(order.id(), order.customerId(), order.checkoutId(), order.merchantId(),
                    order.storeId(), order.storeName(), order.orderNumber(), order.status(), order.reason(),
                    order.placedAt(), order.acceptDueAt(), order.acceptedAt(), order.promisedReadyAt(),
                    order.readyAt(), order.pickedUpAt(), order.cancelledAt(), order.endedAt(), order.currency(), order.itemsTotal(), order.deliveryFee(), delivery, lines);
        }
    }
}
