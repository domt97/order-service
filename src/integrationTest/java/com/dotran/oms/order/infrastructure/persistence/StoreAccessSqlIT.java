package com.dotran.oms.order.infrastructure.persistence;

import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.command.access.MemberSnapshotCmd;
import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.application.repository.StoreAccessRepository;
import com.dotran.oms.order.application.service.access.MemberSnapshotMismatchException;
import com.dotran.oms.order.application.service.access.StoreAccessService;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.application.usecase.access.ApplyMemberSnapshotUseCase.Outcome;
import com.dotran.oms.order.domain.enums.MemberRole;
import com.dotran.oms.order.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** store_access: the version guard, merchant/user scoping, the V6 CHECKs and the row lock the re-read relies on. */
@DisplayName("store_access SQL")
class StoreAccessSqlIT extends PostgresIT {

    private static final String USER = "kc-user-1";

    @Autowired
    private StoreAccessService service;

    @Autowired
    private StoreAccessRepository repository;

    private final UUID member = UUID.randomUUID();
    private final MerchantId merchant = MerchantId.of(UUID.randomUUID());
    private final StoreId s1 = StoreId.of(UUID.randomUUID());
    private final StoreId s2 = StoreId.of(UUID.randomUUID());

    private MemberSnapshotCmd snap(MemberRole role, boolean active, List<StoreId> stores, long version) {
        return snap(member, merchant, USER, role, active, stores, version);
    }

    private static MemberSnapshotCmd snap(UUID member, MerchantId merchant, String user, MemberRole role, boolean active,
                                          List<StoreId> stores, long version) {
        return new MemberSnapshotCmd(EventId.of(UUID.randomUUID()), merchant, member, UserId.of(user), role, active,
                role == MemberRole.OWNER, stores, version);
    }

    private Map<String, Object> row() {
        return jdbc.queryForMap("SELECT role, all_stores, CAST(store_ids AS text) AS stores, active, version "
                + "FROM store_access WHERE member_id = ?", member);
    }

    @Test
    @DisplayName("v0 inserted, v1 replaces it, v1 again and v0 are SKIPPED with the row unchanged")
    void versionGuard() {
        assertThat(service.apply(snap(MemberRole.STAFF, true, List.of(s1), 0))).isEqualTo(Outcome.APPLIED);
        assertThat(service.apply(snap(MemberRole.MANAGER, true, List.of(s1, s2), 1))).isEqualTo(Outcome.APPLIED);
        Map<String, Object> after = row();

        assertThat(service.apply(snap(MemberRole.STAFF, true, List.of(), 1))).isEqualTo(Outcome.SKIPPED);
        assertThat(service.apply(snap(MemberRole.STAFF, true, List.of(), 0))).isEqualTo(Outcome.SKIPPED);

        assertThat(row()).isEqualTo(after);
        assertThat(after).containsEntry("role", "MANAGER").containsEntry("version", 1L).containsEntry("active", true);
        assertThat((String) after.get("stores")).contains(s1.getValue().toString()).contains(s2.getValue().toString());
    }

    @Test
    @DisplayName("REMOVED v2 then an older ACTIVE v1 replayed: stays removed, without stores (access never restored)")
    void removedStaysRemoved() {
        service.apply(snap(MemberRole.STAFF, true, List.of(s1), 0));
        assertThat(service.apply(snap(MemberRole.STAFF, false, List.of(), 2))).isEqualTo(Outcome.APPLIED);
        assertThat(service.apply(snap(MemberRole.STAFF, true, List.of(s1), 1))).isEqualTo(Outcome.SKIPPED);

        assertThat(row()).containsEntry("active", false).containsEntry("stores", "{}").containsEntry("version", 2L);
    }

    @Test
    @DisplayName("rejoin: the same member id with a higher version comes back with another role and stores")
    void rejoin() {
        service.apply(snap(MemberRole.OWNER, true, List.of(), 0));
        service.apply(snap(MemberRole.OWNER, false, List.of(), 1));
        assertThat(service.apply(snap(MemberRole.MANAGER, true, List.of(s2), 2))).isEqualTo(Outcome.APPLIED);

        assertThat(row()).containsEntry("role", "MANAGER").containsEntry("all_stores", false)
                .containsEntry("active", true).containsEntry("stores", "{" + s2.getValue() + "}");
    }

    @Test
    @DisplayName("another merchant or user for a stored member: poison, nothing written, even at a higher version")
    void mismatch() {
        service.apply(snap(MemberRole.STAFF, true, List.of(s1), 3));
        Map<String, Object> before = row();

        assertThatThrownBy(() -> service.apply(snap(member, MerchantId.of(UUID.randomUUID()), USER, MemberRole.STAFF,
                true, List.of(), 9))).isInstanceOf(MemberSnapshotMismatchException.class);
        assertThatThrownBy(() -> service.apply(snap(member, merchant, "kc-user-2", MemberRole.STAFF, true, List.of(),
                9))).isInstanceOf(MemberSnapshotMismatchException.class);
        // An old replay of a mismatching record is poison too, not SKIPPED.
        assertThatThrownBy(() -> service.apply(snap(member, merchant, "kc-user-2", MemberRole.STAFF, true, List.of(),
                0))).isInstanceOf(MemberSnapshotMismatchException.class);

        assertThat(row()).isEqualTo(before);
    }

    @Test
    @DisplayName("another member id for a stored (user, merchant): DataIntegrityViolation, no user id in the message")
    void secondMemberForSameUser() {
        service.apply(snap(MemberRole.STAFF, true, List.of(s1), 0));

        assertThatThrownBy(() -> service.apply(snap(UUID.randomUUID(), merchant, USER, MemberRole.STAFF, true,
                List.of(), 0)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_store_access_user_merchant")
                .message().doesNotContain(USER);
        assertThat(count("SELECT count(*) FROM store_access")).isEqualTo(1);
    }

    @Test
    @DisplayName("store arrays round trip: none and 100")
    void arrays() {
        List<StoreId> hundred = IntStream.range(0, 100).mapToObj(i -> StoreId.of(UUID.randomUUID())).toList();
        service.apply(snap(MemberRole.STAFF, true, hundred, 0));
        assertThat(count("SELECT cardinality(store_ids) FROM store_access WHERE member_id = ?", member)).isEqualTo(100);
        service.apply(snap(MemberRole.STAFF, true, List.of(), 1));
        assertThat(count("SELECT cardinality(store_ids) FROM store_access WHERE member_id = ?", member)).isZero();
    }

    @Test
    @DisplayName("every V6 CHECK by name; an inconsistent REMOVED row is refused by the database too")
    void checks() {
        String insert = "INSERT INTO store_access (member_id, user_id, merchant_id, role, all_stores, store_ids, active, "
                + "version, updated_at) VALUES (?, ?, ?, ?, ?, CAST(? AS uuid[]), ?, ?, now())";
        String one = "{" + s1.getValue() + "}";
        String many = IntStream.range(0, 101).mapToObj(i -> UUID.randomUUID().toString())
                .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        Object[][] broken = {
                {"STAFF", false, many, true, 0L, "ck_store_access_store_count"},
                {"OWNER", false, "{}", true, 0L, "ck_store_access_owner_all"},
                {"MANAGER", true, "{}", true, 0L, "ck_store_access_owner_all"},
                {"STAFF", true, "{}", true, 0L, "ck_store_access_owner_all"},
                {"OWNER", true, one, true, 0L, "ck_store_access_all_no_list"},
                {"STAFF", false, one, false, 0L, "ck_store_access_removed_empty"},
                {"OWNER", true, "{}", false, 0L, "ck_store_access_removed_empty"},
                {"ADMIN", false, "{}", true, 0L, "ck_store_access_role"},
                {"STAFF", false, "{}", true, -1L, "ck_store_access_version"}};
        for (Object[] b : broken) {
            assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), "u-" + UUID.randomUUID(),
                    merchant.getValue(), b[0], b[1], b[2], b[3], b[4]))
                    .as((String) b[5]).isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining((String) b[5]);
        }
        assertThat(jdbc.update(insert, UUID.randomUUID(), "u-ok", merchant.getValue(), "STAFF", false, one, true, 0L))
                .isEqualTo(1);
        assertThat(jdbc.update(insert, UUID.randomUUID(), "u-removed", merchant.getValue(), "OWNER", false, "{}",
                false, 0L)).isEqualTo(1);
    }

    @Test
    @DisplayName("two connections: the second waits on the uncommitted row, then sees it (no lost update)")
    void concurrentSnapshots() throws Exception {
        service.apply(snap(MemberRole.STAFF, true, List.of(s1), 4));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            for (long other : new long[]{5, 3, 6}) {
                jdbc.update("UPDATE store_access SET version = 4 WHERE member_id = ?", member);
                CountDownLatch locked = new CountDownLatch(1);
                Future<?> a = pool.submit(() -> inTx(() -> {
                    assertThat(repository.upsert(snap(MemberRole.MANAGER, true, List.of(s2), 5),
                            Instant.now())).isTrue();
                    locked.countDown();
                    sleep(700);
                    return null;
                }));
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                long start = System.nanoTime();
                Outcome b = service.apply(snap(MemberRole.STAFF, true, List.of(s1), other));
                long waitedMs = (System.nanoTime() - start) / 1_000_000;
                a.get(5, TimeUnit.SECONDS);

                assertThat(waitedMs).as("B waited for A").isGreaterThanOrEqualTo(300);
                // A wrote version 5 and held it uncommitted: B is applied only when newer than 5.
                assertThat(b).isEqualTo(other > 5 ? Outcome.APPLIED : Outcome.SKIPPED);
                assertThat(row().get("version")).isEqualTo(Math.max(other, 5L));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("a row held past lock_timeout (2 s): SQL state 55P03, a TRANSIENT failure (retried without limit, P2)")
    void lockTimeoutIsTransient() throws Exception {
        service.apply(snap(MemberRole.STAFF, true, List.of(s1), 0));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch locked = new CountDownLatch(1);
            Future<?> a = pool.submit(() -> inTx(() -> {
                jdbc.queryForList("SELECT 1 FROM store_access WHERE member_id = ? FOR UPDATE", member);
                locked.countDown();
                sleep(3_000);
                return null;
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();

            Throwable error = org.assertj.core.api.Assertions.catchThrowable(
                    () -> service.apply(snap(MemberRole.STAFF, true, List.of(), 1)));
            a.get(10, TimeUnit.SECONDS);

            // Spring 6.1 reports it as UncategorizedSQLException, not CannotAcquireLockException: P2 must rely on the
            // SQL state (DbFailures.kind), never on the exception class.
            assertThat(error).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(error).hasRootCauseInstanceOf(java.sql.SQLException.class);
            assertThat(((java.sql.SQLException) org.assertj.core.util.Throwables.getRootCause(error)).getSQLState())
                    .isEqualTo("55P03");
            assertThat(DbFailures.kind(error)).isEqualTo(FailureKind.TRANSIENT);
            assertThat(DbFailures.isConnectionFailure(error)).isFalse();
            assertThat(row().get("version")).isEqualTo(0L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("first insert race: B waits on A's uncommitted new row, then SKIPPED (same version) or 23505 (other id)")
    void firstInsertRace() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            // Same member, same version: B takes the conflict path once A commits.
            assertThat(raceAgainstUncommittedInsert(pool,
                    () -> service.apply(snap(MemberRole.STAFF, true, List.of(), 0)))).isEqualTo(Outcome.SKIPPED);
            assertThat(row()).containsEntry("role", "MANAGER").containsEntry("version", 0L);

            // Another member id for the same (user, merchant): the unique index makes B wait, then refuses it.
            jdbc.execute("TRUNCATE TABLE store_access");
            assertThatThrownBy(() -> raceAgainstUncommittedInsert(pool, () -> service.apply(snap(UUID.randomUUID(),
                    merchant, USER, MemberRole.STAFF, true, List.of(), 0))))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("uk_store_access_user_merchant");
            assertThat(count("SELECT count(*) FROM store_access")).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    /** A inserts this test's member (v0, MANAGER) and holds it uncommitted for 700 ms while B runs; B must wait. */
    private Outcome raceAgainstUncommittedInsert(ExecutorService pool, java.util.function.Supplier<Outcome> b)
            throws Exception {
        CountDownLatch inserted = new CountDownLatch(1);
        Future<?> a = pool.submit(() -> inTx(() -> {
            assertThat(repository.upsert(snap(MemberRole.MANAGER, true, List.of(s2), 0), Instant.now())).isTrue();
            inserted.countDown();
            sleep(700);
            return null;
        }));
        assertThat(inserted.await(5, TimeUnit.SECONDS)).isTrue();
        long start = System.nanoTime();
        try {
            return b.get();
        } finally {
            assertThat((System.nanoTime() - start) / 1_000_000).as("B waited for A").isGreaterThanOrEqualTo(300);
            a.get(5, TimeUnit.SECONDS);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private boolean mayAct(String user, MerchantId m, StoreId store) {
        return inTx(() -> repository.mayAct(UserId.of(user), m, store));
    }

    @Test
    @DisplayName("mayAct: an active member with the store or all stores yes; another store, inactive, another merchant, another user, no row no")
    void mayAct() {
        grantAccess("kc-staff", merchant.getValue(), "STAFF", false, true, s1.getValue());
        grantAccess("kc-owner", merchant.getValue(), "OWNER", true, true);
        grantAccess("kc-gone", merchant.getValue(), "STAFF", false, false);
        MerchantId other = MerchantId.of(UUID.randomUUID());
        grantAccess("kc-elsewhere", other.getValue(), "STAFF", false, true, s1.getValue());

        assertThat(mayAct("kc-staff", merchant, s1)).isTrue();
        assertThat(mayAct("kc-owner", merchant, s2)).isTrue();
        assertThat(mayAct("kc-staff", merchant, s2)).as("store not listed").isFalse();
        assertThat(mayAct("kc-gone", merchant, s1)).as("inactive").isFalse();
        assertThat(mayAct("kc-elsewhere", merchant, s1)).as("member of another merchant").isFalse();
        assertThat(mayAct("kc-staff", other, s1)).as("same store id, another merchant").isFalse();
        assertThat(mayAct("kc-nobody", merchant, s1)).as("no row").isFalse();
        assertThat(mayAct("kc-owner", other, s1)).as("OWNER of M asking for another merchant").isFalse();
    }

    @Test
    @DisplayName("the access query uses uk_store_access_user_merchant (seq scans off)")
    void mayActPlan() {
        String plan = tx.execute(st -> {
            jdbc.execute("SET LOCAL enable_seqscan = off");
            return String.join("\n", new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc)
                    .queryForList("EXPLAIN " + StoreAccessPersistenceAdapter.MAY_ACT,
                            new org.springframework.jdbc.core.namedparam.MapSqlParameterSource()
                                    .addValue("userId", "kc-x").addValue("merchantId", merchant.getValue())
                                    .addValue("storeId", s1.getValue()), String.class));
        });
        assertThat(plan).contains("uk_store_access_user_merchant");
    }
}
