package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.OrderId;
import com.dotran.oms.order.application.client.DeliveryPartnerClient.Booking;
import com.dotran.oms.order.application.repository.DeliveryRepository;
import com.dotran.oms.order.domain.enums.DeliveryProblem;
import com.dotran.oms.order.domain.enums.DeliveryState;
import com.dotran.oms.order.domain.model.Delivery;
import com.dotran.oms.order.domain.valueobject.DeliverySnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import static com.dotran.oms.order.infrastructure.persistence.JdbcValues.instant;
import static com.dotran.oms.order.infrastructure.persistence.JdbcValues.offset;

/** {@link DeliveryRepository} with plain JDBC. The recipient's data is read from the order, only for a booking call. */
@PersistenceAdapter
@RequiredArgsConstructor
public class DeliveryPersistenceAdapter implements DeliveryRepository {

    private static final String INSERT_DUE = """
            INSERT INTO deliveries (order_id, merchant_id, state, cash_amount, currency, next_at, created_at, updated_at)
            VALUES (:orderId, :merchantId, 'BOOK_DUE', :cash, :currency, :now, :now, :now)
            ON CONFLICT (order_id) DO NOTHING
            """;
    // The statuses as literals: within the predicate of ix_orders_store_open. The row locks keep a store's cancel out while
    // this inserts. ON CONFLICT: another instance can have inserted after this statement's snapshot.
    static final String INSERT_MISSING = """
            INSERT INTO deliveries (order_id, merchant_id, state, cash_amount, currency, next_at, created_at, updated_at)
            SELECT o.id, o.merchant_id, 'BOOK_DUE', o.items_total + o.delivery_fee_amount, o.currency, :now, :now, :now
            FROM (SELECT id, merchant_id, items_total, delivery_fee_amount, currency FROM orders
                  WHERE status IN ('ACCEPTED', 'PREPARING', 'READY') AND delivery_fee_amount IS NOT NULL
                    AND NOT EXISTS (SELECT 1 FROM deliveries d WHERE d.order_id = orders.id)
                  ORDER BY accepted_at
                  LIMIT :limit
                  FOR UPDATE OF orders SKIP LOCKED) o
            ON CONFLICT (order_id) DO NOTHING
            """;
    static final String CLAIM_BOOKING = """
            UPDATE deliveries SET attempts = attempts + 1, next_at = :leaseUntil, updated_at = :now
            WHERE order_id = (SELECT order_id FROM deliveries
                              WHERE state = 'BOOK_DUE' AND next_at <= :now
                              ORDER BY next_at
                              LIMIT 1
                              FOR UPDATE SKIP LOCKED)
            RETURNING order_id, merchant_id, state, attempts, cash_amount, currency
            """;
    private static final String DROP_OFF = """
            SELECT order_number, recipient_name, phone, line1, line2, ward, district, city, postal_code, country
            FROM orders WHERE id = :orderId AND merchant_id = :merchantId
            """;
    private static final String OF_CLAIM = """
            WHERE order_id = :orderId AND merchant_id = :merchantId AND state = :state AND attempts = :attempts
            """;
    private static final String BOOKED = """
            UPDATE deliveries SET state = 'BOOKED', next_at = NULL, booked_at = :now, updated_at = :now,
                partner_ref = COALESCE(CAST(:partnerRef AS varchar), partner_ref)
            """ + OF_CLAIM;
    private static final String LATE_REF = """
            UPDATE deliveries SET partner_ref = :partnerRef, updated_at = :now
            WHERE order_id = :orderId AND merchant_id = :merchantId AND partner_ref IS NULL
            """;
    private static final String REFUSED = """
            UPDATE deliveries SET state = 'BOOK_REFUSED', next_at = NULL, updated_at = :now
            """ + OF_CLAIM;
    private static final String RETRY = """
            UPDATE deliveries SET next_at = :nextAt, updated_at = :now
            """ + OF_CLAIM;
    private static final String MERCHANT_OF = "SELECT merchant_id FROM deliveries WHERE order_id = :orderId";
    private static final String LOCK = """
            SELECT order_id, merchant_id, state, cash_amount, currency, cash_collected, problem FROM deliveries
            WHERE order_id = :orderId AND merchant_id = :merchantId
            FOR UPDATE
            """;
    private static final String REPORTED = """
            UPDATE deliveries SET
                state = CASE WHEN :provesBooking THEN 'BOOKED' ELSE state END,
                next_at = CASE WHEN :provesBooking THEN NULL ELSE next_at END,
                booked_at = CASE WHEN :provesBooking THEN COALESCE(booked_at, CAST(:now AS timestamptz)) ELSE booked_at END,
                cash_collected = COALESCE(cash_collected, CAST(:cash AS numeric)),
                problem_at = CASE WHEN problem IS NULL AND CAST(:problem AS varchar) IS NOT NULL
                                  THEN CAST(:now AS timestamptz) ELSE problem_at END,
                problem = COALESCE(problem, CAST(:problem AS varchar)),
                updated_at = :now
            WHERE order_id = :orderId AND merchant_id = :merchantId
            """;
    static final String OLDEST = """
            SELECT (SELECT min(created_at) FROM deliveries WHERE state = 'BOOK_DUE' AND next_at IS NOT NULL) AS booking_due,
                   (SELECT min(ready_at) FROM orders WHERE status = 'READY') AS ready,
                   (SELECT min(picked_up_at) FROM orders WHERE status = 'DELIVERING') AS on_its_way
            """;

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    public boolean insertDue(OrderId orderId, MerchantId merchantId, BigDecimal cashAmount, String currency, Instant now) {
        return jdbc.update(INSERT_DUE, key(orderId, merchantId).addValue("cash", cashAmount)
                .addValue("currency", currency).addValue("now", offset(now))) == 1;
    }

    @Override
    public int insertMissing(int limit, Instant now) {
        return jdbc.update(INSERT_MISSING, new MapSqlParameterSource("limit", limit).addValue("now", offset(now)));
    }

    @Override
    public Optional<Claim> claimBooking(Instant now, Duration lease) {
        return jdbc.query(CLAIM_BOOKING, new MapSqlParameterSource("now", offset(now))
                .addValue("leaseUntil", offset(now.plus(lease))), (rs, i) -> new Claimed(
                OrderId.of(rs.getObject("order_id", UUID.class)), MerchantId.of(rs.getObject("merchant_id", UUID.class)),
                DeliveryState.valueOf(rs.getString("state")), rs.getInt("attempts"), rs.getBigDecimal("cash_amount"),
                rs.getString("currency"))).stream().findFirst().map(this::withDropOff);
    }

    private Claim withDropOff(Claimed c) {
        return jdbc.queryForObject(DROP_OFF, key(c.orderId(), c.merchantId()), (rs, i) -> new Claim(c.orderId(),
                c.merchantId(), c.state(), c.attempts(), new Booking(c.orderId(), rs.getString("order_number"),
                dropOff(rs), c.cashAmount(), c.currency())));
    }

    private static DeliverySnapshot dropOff(ResultSet rs) throws SQLException {
        return new DeliverySnapshot(rs.getString("recipient_name"), rs.getString("phone"), rs.getString("line1"),
                rs.getString("line2"), rs.getString("ward"), rs.getString("district"), rs.getString("city"),
                rs.getString("postal_code"), rs.getString("country"));
    }

    @Override
    public boolean booked(Claim claim, String partnerRef, Instant now) {
        MapSqlParameterSource params = of(claim, now).addValue("partnerRef", partnerRef);
        if (jdbc.update(BOOKED, params) == 1) {
            return true;
        }
        if (partnerRef != null) {
            jdbc.update(LATE_REF, params);
        }
        return false;
    }

    @Override
    public boolean refused(Claim claim, Instant now) {
        return jdbc.update(REFUSED, of(claim, now)) == 1;
    }

    @Override
    public boolean retry(Claim claim, Instant nextAt, Instant now) {
        return jdbc.update(RETRY, of(claim, now).addValue("nextAt", offset(nextAt))) == 1;
    }

    @Override
    public Optional<MerchantId> merchantOf(OrderId orderId) {
        return jdbc.query(MERCHANT_OF, new MapSqlParameterSource("orderId", orderId.getValue()),
                (rs, i) -> MerchantId.of(rs.getObject("merchant_id", UUID.class))).stream().findFirst();
    }

    @Override
    public Optional<Delivery> lock(OrderId orderId, MerchantId merchantId) {
        return jdbc.query(LOCK, key(orderId, merchantId), (rs, i) -> {
            String problem = rs.getString("problem");
            return new Delivery(orderId, merchantId, DeliveryState.valueOf(rs.getString("state")),
                    rs.getBigDecimal("cash_amount"), rs.getString("currency"), rs.getBigDecimal("cash_collected"),
                    problem == null ? null : DeliveryProblem.valueOf(problem));
        }).stream().findFirst();
    }

    @Override
    public void reported(OrderId orderId, MerchantId merchantId, boolean provesBooking, BigDecimal cashCollected,
                         DeliveryProblem problem, Instant now) {
        jdbc.update(REPORTED, key(orderId, merchantId).addValue("provesBooking", provesBooking)
                .addValue("cash", cashCollected).addValue("problem", problem == null ? null : problem.name())
                .addValue("now", offset(now)));
    }

    @Override
    public Oldest oldest() {
        return jdbc.queryForObject(OLDEST, new MapSqlParameterSource(), (rs, i) -> new Oldest(
                instant(rs.getObject("booking_due", OffsetDateTime.class)),
                instant(rs.getObject("ready", OffsetDateTime.class)),
                instant(rs.getObject("on_its_way", OffsetDateTime.class))));
    }

    private static MapSqlParameterSource key(OrderId orderId, MerchantId merchantId) {
        return new MapSqlParameterSource("orderId", orderId.getValue()).addValue("merchantId", merchantId.getValue());
    }

    private static MapSqlParameterSource of(Claim claim, Instant now) {
        return key(claim.orderId(), claim.merchantId()).addValue("state", claim.state().name())
                .addValue("attempts", claim.attempts()).addValue("now", offset(now));
    }

    private record Claimed(OrderId orderId, MerchantId merchantId, DeliveryState state, int attempts, BigDecimal cashAmount,
                           String currency) {
    }
}
