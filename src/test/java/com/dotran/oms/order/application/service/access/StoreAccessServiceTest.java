package com.dotran.oms.order.application.service.access;

import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.order.application.command.access.MemberSnapshotCmd;
import com.dotran.oms.order.application.repository.StoreAccessRepository;
import com.dotran.oms.order.application.repository.StoreAccessRepository.StoredMember;
import com.dotran.oms.order.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.order.application.usecase.access.ApplyMemberSnapshotUseCase.Outcome;
import com.dotran.oms.order.domain.enums.MemberRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("StoreAccessService")
class StoreAccessServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-12T09:00:00.123456789Z");

    @Mock private StoreAccessRepository repository;
    @Mock private TransactionTimeoutRepository timeouts;
    private StoreAccessService service;
    private final MemberSnapshotCmd cmd = new MemberSnapshotCmd(EventId.of(UUID.randomUUID()),
            MerchantId.of(UUID.randomUUID()), UUID.randomUUID(), UserId.of("kc-user-1"), MemberRole.STAFF, true, false,
            List.of(), 4);

    @BeforeEach
    void setUp() {
        service = new StoreAccessService(repository, timeouts, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("the upsert wrote: APPLIED, after the local timeouts, at the time truncated to microseconds")
    void applied() {
        when(repository.upsert(cmd, Instant.parse("2026-12-12T09:00:00.123456Z"))).thenReturn(true);

        assertThat(service.apply(cmd)).isEqualTo(Outcome.APPLIED);

        InOrder order = inOrder(timeouts, repository);
        order.verify(timeouts).applyLocal(Duration.ofSeconds(2), Duration.ofSeconds(3));
        order.verify(repository).upsert(any(), any());
        verify(repository, never()).stored(any(), any(), any());
    }

    @Test
    @DisplayName("same or higher stored version, same merchant and user: SKIPPED (redelivery, replay, older snapshot)")
    void skipped() {
        when(repository.upsert(any(), any())).thenReturn(false);
        when(repository.stored(cmd.memberId(), cmd.merchantId(), cmd.userId()))
                .thenReturn(Optional.of(new StoredMember(true, 4)), Optional.of(new StoredMember(true, 9)));

        assertThat(service.apply(cmd)).isEqualTo(Outcome.SKIPPED);
        assertThat(service.apply(cmd)).isEqualTo(Outcome.SKIPPED);
    }

    @Test
    @DisplayName("another merchant or user is poison, checked before the version (an old replay is not hidden)")
    void mismatch() {
        when(repository.upsert(any(), any())).thenReturn(false);
        when(repository.stored(any(), any(), any())).thenReturn(Optional.of(new StoredMember(false, 99)));

        assertThatThrownBy(() -> service.apply(cmd)).isInstanceOf(MemberSnapshotMismatchException.class)
                .message().doesNotContain("kc-user-1").doesNotContain(cmd.memberId().toString());
    }

    @Test
    @DisplayName("no row, or a lower version the guard did not write: IllegalStateException (retried, never guessed)")
    void impossible() {
        when(repository.upsert(any(), any())).thenReturn(false);
        when(repository.stored(any(), any(), any()))
                .thenReturn(Optional.empty(), Optional.of(new StoredMember(true, 3)));

        assertThatThrownBy(() -> service.apply(cmd)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.apply(cmd)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("one transaction of 5 s, not read-only (poll sizing assumes it)")
    void transactionBoundary() throws Exception {
        Transactional tx = StoreAccessService.class.getMethod("apply", MemberSnapshotCmd.class)
                .getAnnotation(Transactional.class);
        assertThat(tx.timeout()).isEqualTo(5);
        assertThat(tx.readOnly()).isFalse();
        assertThat(StoreAccessService.class.getAnnotation(Transactional.class)).isNull();
    }
}
