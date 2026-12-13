package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.command.access.MemberSnapshotCmd;
import com.dotran.oms.order.application.repository.StoreAccessRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code store_access} with plain JDBC (ADR 0008). The upsert writes only a newer version for the same merchant and
 * user (system rule 4: a member of another merchant is never changed). Postgres locks the conflicting row even when
 * the DO UPDATE condition is false, until the transaction ends, so {@link #stored} reads a row nobody can change. It is
 * the one query by id alone and returns only a comparison and a version, never the stored ids.
 */
@PersistenceAdapter
@RequiredArgsConstructor
public class StoreAccessPersistenceAdapter implements StoreAccessRepository {

    private static final String UPSERT = """
            INSERT INTO store_access (member_id, user_id, merchant_id, role, all_stores, store_ids, active, version,
                                      updated_at)
            VALUES (:memberId, :userId, :merchantId, :role, :allStores, CAST(:storeIds AS uuid[]), :active, :version,
                    :appliedAt)
            ON CONFLICT (member_id) DO UPDATE
                SET role       = EXCLUDED.role,
                    all_stores = EXCLUDED.all_stores,
                    store_ids  = EXCLUDED.store_ids,
                    active     = EXCLUDED.active,
                    version    = EXCLUDED.version,
                    updated_at = EXCLUDED.updated_at
                WHERE store_access.version < EXCLUDED.version
                  AND store_access.merchant_id = EXCLUDED.merchant_id
                  AND store_access.user_id = EXCLUDED.user_id
            """;
    private static final String STORED = """
            SELECT (merchant_id = :merchantId AND user_id = :userId) AS same, version
            FROM store_access WHERE member_id = :memberId
            """;

    /** Public for the query-plan test (StoreAccessSqlIT). */
    public static final String MAY_ACT = """
            SELECT EXISTS (SELECT 1 FROM store_access
                           WHERE user_id = :userId AND merchant_id = :merchantId AND active
                             AND (all_stores OR CAST(:storeId AS uuid) = ANY (store_ids)))
            """;

    private final NamedParameterJdbcTemplate jdbc;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean upsert(MemberSnapshotCmd snapshot, Instant appliedAt) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("memberId", snapshot.memberId())
                .addValue("userId", snapshot.userId().getValue())
                .addValue("merchantId", snapshot.merchantId().getValue())
                .addValue("role", snapshot.role().name())
                .addValue("allStores", snapshot.allStores())
                .addValue("storeIds", JdbcValues.uuidArray(snapshot.storeIds().stream().map(StoreId::getValue).toList()))
                .addValue("active", snapshot.active())
                .addValue("version", snapshot.version())
                .addValue("appliedAt", JdbcValues.offset(appliedAt));
        return jdbc.update(UPSERT, params) == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<StoredMember> stored(UUID memberId, MerchantId merchantId, UserId userId) {
        List<StoredMember> rows = jdbc.query(STORED, new MapSqlParameterSource()
                        .addValue("memberId", memberId)
                        .addValue("merchantId", merchantId.getValue())
                        .addValue("userId", userId.getValue()),
                (rs, n) -> new StoredMember(rs.getBoolean("same"), rs.getLong("version")));
        return rows.stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean mayAct(UserId userId, MerchantId merchantId, StoreId storeId) {
        Boolean may = jdbc.queryForObject(MAY_ACT, new MapSqlParameterSource()
                .addValue("userId", userId.getValue())
                .addValue("merchantId", merchantId.getValue())
                .addValue("storeId", storeId.getValue()), Boolean.class);
        return Boolean.TRUE.equals(may);
    }
}
