package com.dotran.oms.order.domain.model;

import com.dotran.oms.order.domain.valueobject.RejectionReason;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.core.domain.id.CustomerId;
import com.dotran.oms.core.domain.id.EventId;
import com.dotran.oms.order.common.id.CartId;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.CheckoutStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CheckoutTest {

    @Test
    @DisplayName("pending carries reserveDueAt; a PENDING checkout without it is refused")
    void pending() {
        Instant now = Instant.parse("2026-11-21T03:00:00Z");
        Checkout c = Checkout.pending(CustomerId.of(UUID.randomUUID()), CartId.of(UUID.randomUUID()), 3,
                "a".repeat(64), EventId.of(UUID.randomUUID()), now, now, now.plusSeconds(150));
        assertThat(c.status()).isEqualTo(CheckoutStatus.PENDING);
        assertThat(c.reserveDueAt()).isEqualTo(now.plusSeconds(150));
        assertThat(c.answersWithRejection()).isFalse();
        assertThat(c.isPlaced()).isFalse();
        assertThatThrownBy(() -> new Checkout(CheckoutId.newId(), c.customerId(), c.cartId(), 3,
                CheckoutStatus.PENDING, c.contentHash(), null, c.causationId(), now, now, null, null, now))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("expired: reason EXPIRED, no hash and no causation id, answers every content; other statuses need both")
    void expired() {
        Instant now = Instant.parse("2026-11-21T03:00:00Z");
        Checkout c = Checkout.expired(CustomerId.of(UUID.randomUUID()), CartId.of(UUID.randomUUID()), 3, now);
        assertThat(c.status()).isEqualTo(CheckoutStatus.EXPIRED);
        assertThat(c.reasons()).containsExactly(RejectionReason.checkout(RejectionCode.EXPIRED));
        assertThat(c.contentHash()).isNull();
        assertThat(c.causationId()).isNull();
        assertThat(c.answersWithRejection()).isTrue();
        assertThat(c.answers("a".repeat(64))).isTrue();
        for (CheckoutStatus status : CheckoutStatus.values()) {
            if (status != CheckoutStatus.EXPIRED) {
                assertThatThrownBy(() -> new Checkout(c.id(), c.customerId(), c.cartId(), 3, status, null, c.reasons(),
                        EventId.of(UUID.randomUUID()), now, now, now, now, now))
                        .isInstanceOf(NullPointerException.class).hasMessage("contentHash");
                assertThatThrownBy(() -> new Checkout(c.id(), c.customerId(), c.cartId(), 3, status, "a".repeat(64),
                        c.reasons(), null, now, now, now, now, now))
                        .isInstanceOf(NullPointerException.class).hasMessage("causationId");
            }
        }
    }

    @Test
    @DisplayName("answers: a stored content only its own hash")
    void answersOwnContent() {
        Instant now = Instant.parse("2026-11-21T03:00:00Z");
        Checkout c = Checkout.pending(CustomerId.of(UUID.randomUUID()), CartId.of(UUID.randomUUID()), 3,
                "a".repeat(64), EventId.of(UUID.randomUUID()), now, now, now.plusSeconds(150));
        assertThat(c.answers("a".repeat(64))).isTrue();
        assertThat(c.answers("b".repeat(64))).isFalse();
    }
}
