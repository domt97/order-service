package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.application.command.order.StoreOrderRef;
import com.dotran.oms.order.application.dto.order.StoreOrderCursor;
import com.dotran.oms.order.application.dto.order.StoreOrderList;
import com.dotran.oms.order.application.dto.order.StoreOrderView;
import com.dotran.oms.order.application.repository.StoreOrderViewRepository;
import com.dotran.oms.order.domain.enums.DriverSearch;
import com.dotran.oms.order.domain.enums.OrderStatus;
import com.dotran.oms.order.domain.enums.StoreRejectReason;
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
 * The store's read side with plain JDBC. Every query filters by merchant and store and needs
 * {@code confirmed_at IS NOT NULL}; none selects a delivery column (decision Q-E). The list queries repeat the partial
 * indexes' predicates as literals so the planner can use them (V4: {@code ix_orders_store_awaiting},
 * {@code ix_orders_store_decided}; V13: {@code ix_orders_store_open}, {@code ix_orders_store_ended}), and each page is a keyset read: first page and next page are separate statements,
 * so no {@code :after IS NULL OR …} branch hides the index condition.
 */
@PersistenceAdapter
@RequiredArgsConstructor
public class StoreOrderViewPersistenceAdapter implements StoreOrderViewRepository {

    private static final String COLUMNS = """
            id, order_number, status, placed_at, confirmed_at, accept_due_at, accepted_at, promised_ready_at,
            decided_at, preparing_at, ready_at, picked_up_at, ended_at, reject_reason, cancel_reason, currency, items_total,
            delivery_fee_amount,
            (SELECT CASE WHEN d.state = 'BOOK_REFUSED' THEN 'REFUSED'
                         WHEN d.state = 'BOOK_DUE' AND d.attempts >= 3 THEN 'SEARCHING' END
             FROM deliveries d
             WHERE d.order_id = orders.id AND orders.status IN ('ACCEPTED', 'PREPARING', 'READY')) AS driver
            """;
    private static final String SCOPE = """
            merchant_id = :merchantId AND store_id = :storeId AND confirmed_at IS NOT NULL
            """;
    private static final String FIND = "SELECT " + COLUMNS + "FROM orders WHERE id = :id AND " + SCOPE;
    private static final String AWAITING = "SELECT " + COLUMNS + "FROM orders WHERE " + SCOPE + """
              AND status = 'PLACED' AND stock_state = 'CONFIRMED'
            """;
    private static final String AWAITING_FIRST = AWAITING + "ORDER BY accept_due_at, id LIMIT :limit";
    static final String AWAITING_NEXT = AWAITING + """
              AND (accept_due_at, id) > (CAST(:afterKey AS timestamptz), CAST(:afterId AS uuid))
            ORDER BY accept_due_at, id LIMIT :limit
            """;
    private static final String DECIDED = "SELECT " + COLUMNS + "FROM orders WHERE " + SCOPE + """
              AND status = :status AND decided_at IS NOT NULL
            """;
    private static final String DECIDED_FIRST = DECIDED + "ORDER BY decided_at DESC, id DESC LIMIT :limit";
    static final String DECIDED_NEXT = DECIDED + """
              AND (decided_at, id) < (CAST(:afterKey AS timestamptz), CAST(:afterId AS uuid))
            ORDER BY decided_at DESC, id DESC LIMIT :limit
            """;
    private static final String OPEN = "SELECT " + COLUMNS + "FROM orders WHERE " + SCOPE + """
              AND status IN ('ACCEPTED', 'PREPARING', 'READY', 'DELIVERING')
            """;
    private static final String OPEN_FIRST = OPEN + "ORDER BY accepted_at, id LIMIT :limit";
    static final String OPEN_NEXT = OPEN + """
              AND (accepted_at, id) > (CAST(:afterKey AS timestamptz), CAST(:afterId AS uuid))
            ORDER BY accepted_at, id LIMIT :limit
            """;
    private static final String ENDED = "SELECT " + COLUMNS + "FROM orders WHERE " + SCOPE + """
              AND ended_at IS NOT NULL
            """;
    private static final String ENDED_FIRST = ENDED + "ORDER BY ended_at DESC, id DESC LIMIT :limit";
    static final String ENDED_NEXT = ENDED + """
              AND (ended_at, id) < (CAST(:afterKey AS timestamptz), CAST(:afterId AS uuid))
            ORDER BY ended_at DESC, id DESC LIMIT :limit
            """;
    private static final String LINES = """
            SELECT order_id, sku, product_name, sku_name, quantity, unit_price, line_total, note
            FROM order_lines WHERE order_id = ANY (CAST(:ids AS uuid[]))
            ORDER BY order_id, sku
            """;

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    public Optional<StoreOrderView> find(StoreOrderRef ref) {
        return withLines(jdbc.query(FIND, scope(ref.merchantId(), ref.storeId()).addValue("id", ref.orderId().getValue()),
                (rs, i) -> row(rs))).stream().findFirst();
    }

    @Override
    public List<StoreOrderView> list(MerchantId merchantId, StoreId storeId, StoreOrderList list,
                                     StoreOrderCursor after, int limit) {
        MapSqlParameterSource params = scope(merchantId, storeId).addValue("limit", limit);
        if (after != null) {
            params.addValue("afterKey", offset(after.sortKey())).addValue("afterId", after.id());
        }
        String sql = switch (list) {
            case PLACED -> after == null ? AWAITING_FIRST : AWAITING_NEXT;
            case OPEN -> after == null ? OPEN_FIRST : OPEN_NEXT;
            case ENDED -> after == null ? ENDED_FIRST : ENDED_NEXT;
            case ACCEPTED, REJECTED -> {
                params.addValue("status", OrderStatus.valueOf(list.name()).name());
                yield after == null ? DECIDED_FIRST : DECIDED_NEXT;
            }
        };
        return withLines(jdbc.query(sql, params, (rs, i) -> row(rs)));
    }

    private static MapSqlParameterSource scope(MerchantId merchantId, StoreId storeId) {
        return new MapSqlParameterSource()
                .addValue("merchantId", merchantId.getValue())
                .addValue("storeId", storeId.getValue());
    }

    /** One query for the lines of all the rows, attached in the rows' order. */
    private List<StoreOrderView> withLines(List<StoreOrderView> rows) {
        if (rows.isEmpty()) {
            return rows;
        }
        Map<UUID, List<StoreOrderView.Line>> lines = new LinkedHashMap<>();
        rows.forEach(r -> lines.put(r.id(), new ArrayList<>()));
        jdbc.query(LINES, new MapSqlParameterSource("ids", uuidArray(lines.keySet())), rs -> {
            lines.get(rs.getObject("order_id", UUID.class)).add(new StoreOrderView.Line(rs.getString("sku"),
                    rs.getString("product_name"), rs.getString("sku_name"), rs.getInt("quantity"),
                    rs.getBigDecimal("unit_price"), rs.getBigDecimal("line_total"), rs.getString("note")));
        });
        return rows.stream().map(r -> new StoreOrderView(r.id(), r.orderNumber(), r.status(), r.placedAt(),
                r.confirmedAt(), r.acceptDueAt(), r.acceptedAt(), r.promisedReadyAt(), r.decidedAt(),
                r.preparingAt(), r.readyAt(), r.pickedUpAt(), r.endedAt(), r.rejectReason(), r.cancelReason(), r.currency(),
                r.itemsTotal(), r.deliveryFee(), r.driver(), lines.get(r.id()))).toList();
    }

    private static StoreOrderView row(ResultSet rs) throws SQLException {
        String rejectReason = rs.getString("reject_reason");
        String driver = rs.getString("driver");
        return new StoreOrderView(rs.getObject("id", UUID.class), rs.getString("order_number"),
                OrderStatus.valueOf(rs.getString("status")),
                instant(rs.getObject("placed_at", OffsetDateTime.class)),
                instant(rs.getObject("confirmed_at", OffsetDateTime.class)),
                instant(rs.getObject("accept_due_at", OffsetDateTime.class)),
                instant(rs.getObject("accepted_at", OffsetDateTime.class)),
                instant(rs.getObject("promised_ready_at", OffsetDateTime.class)),
                instant(rs.getObject("decided_at", OffsetDateTime.class)),
                instant(rs.getObject("preparing_at", OffsetDateTime.class)),
                instant(rs.getObject("ready_at", OffsetDateTime.class)),
                instant(rs.getObject("picked_up_at", OffsetDateTime.class)),
                instant(rs.getObject("ended_at", OffsetDateTime.class)),
                rejectReason == null ? null : StoreRejectReason.valueOf(rejectReason),
                rs.getString("cancel_reason"),
                rs.getString("currency"), rs.getBigDecimal("items_total"), rs.getBigDecimal("delivery_fee_amount"),
                driver == null ? null : DriverSearch.valueOf(driver), List.of());
    }
}
