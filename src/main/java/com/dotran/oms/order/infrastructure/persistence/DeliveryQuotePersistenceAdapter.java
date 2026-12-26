package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.order.application.repository.DeliveryQuoteRepository;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** {@code delivery_quotes} with plain JDBC. Scoped by the customer (system rule 4); a store's merchant never changes. */
@PersistenceAdapter
@RequiredArgsConstructor
public class DeliveryQuotePersistenceAdapter implements DeliveryQuoteRepository {

    // GREATEST: an instance whose clock is behind must not make a quote older than the customer was told.
    private static final String SHOWN = """
            INSERT INTO delivery_quotes (id, customer_id, merchant_id, store_id, fee, currency, quoted_at)
            VALUES (:id, :customerId, :merchantId, :storeId, :fee, :currency, :quotedAt)
            ON CONFLICT (customer_id, store_id, fee, currency) DO UPDATE
                SET quoted_at = GREATEST(delivery_quotes.quoted_at, EXCLUDED.quoted_at)
                WHERE delivery_quotes.merchant_id = EXCLUDED.merchant_id
            RETURNING id
            """;
    private static final String FIND_SHOWN = """
            SELECT id, merchant_id, store_id, fee, currency, quoted_at FROM delivery_quotes
            WHERE id = ANY (CAST(:ids AS uuid[])) AND customer_id = :customerId
            """;
    // ARRAY(...): the rows are chosen and locked once. A row shown again meanwhile is checked again and stays.
    private static final String PURGE = """
            DELETE FROM delivery_quotes WHERE id = ANY (ARRAY(
                SELECT id FROM delivery_quotes WHERE quoted_at < :before
                ORDER BY quoted_at LIMIT :limit FOR UPDATE SKIP LOCKED))
            """;

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID shown(CustomerId customerId, MerchantId merchantId, StoreId storeId, DeliveryFee fee,
                      Instant quotedAt) {
        List<UUID> ids = jdbc.queryForList(SHOWN, new MapSqlParameterSource()
                .addValue("id", UUID.randomUUID())
                .addValue("customerId", customerId.getValue())
                .addValue("merchantId", merchantId.getValue())
                .addValue("storeId", storeId.getValue())
                .addValue("fee", fee.amount())
                .addValue("currency", fee.currency())
                .addValue("quotedAt", JdbcValues.offset(quotedAt)), UUID.class);
        if (ids.isEmpty()) {
            throw new IllegalStateException("delivery_quotes row of store " + storeId.getValue()
                    + " belongs to another merchant than " + merchantId.getValue());
        }
        return ids.get(0);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ShownQuote> findShown(CustomerId customerId, Set<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.query(FIND_SHOWN, new MapSqlParameterSource()
                .addValue("ids", JdbcValues.uuidArray(ids))
                .addValue("customerId", customerId.getValue()), (rs, i) -> new ShownQuote(
                rs.getObject("id", UUID.class), rs.getObject("merchant_id", UUID.class),
                rs.getObject("store_id", UUID.class),
                new DeliveryFee(rs.getBigDecimal("fee"), rs.getString("currency")),
                JdbcValues.instant(rs.getObject("quoted_at", OffsetDateTime.class))));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int deleteShownBefore(Instant before, int limit) {
        return jdbc.update(PURGE, new MapSqlParameterSource()
                .addValue("before", JdbcValues.offset(before)).addValue("limit", limit));
    }
}
