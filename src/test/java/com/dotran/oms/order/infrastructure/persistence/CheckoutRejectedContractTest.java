package com.dotran.oms.order.infrastructure.persistence;

import java.math.BigDecimal;
import com.dotran.oms.order.domain.valueobject.DeliveryFee;
import com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd;
import com.dotran.oms.order.application.config.CheckoutProperties;
import com.dotran.oms.order.application.event.CheckoutReplyFactory;
import com.dotran.oms.order.application.event.OutboxMessage;
import com.dotran.oms.order.application.service.checkout.PlaceCheckoutValidator;
import com.dotran.oms.order.common.id.CheckoutId;
import com.dotran.oms.order.domain.enums.RejectionCode;
import com.dotran.oms.order.domain.valueobject.RejectionReason;
import com.dotran.oms.order.support.Checkouts;
import com.dotran.oms.order.support.ContractSchemas;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.dotran.oms.order.support.Checkouts.NOW;
import static com.dotran.oms.order.support.Checkouts.STORE;
import static org.assertj.core.api.Assertions.assertThat;

/** The outbox payload as Debezium publishes it (OutboxPayloadSerializer) against the copied contracts. */
@DisplayName("CheckoutRejected / PlaceCheckout contracts")
class CheckoutRejectedContractTest {

    private final OutboxPayloadSerializer serializer = new OutboxPayloadSerializer();
    private final CheckoutReplyFactory factory = new CheckoutReplyFactory();
    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(OutboxMessage message) throws Exception {
        return mapper.readTree(serializer.toJson(message.payload()));
    }

    @Test
    @DisplayName("a rejection with checkout-, store- and line-level reasons validates; absent ids are left out")
    void rejected() throws Exception {
        PlaceCheckoutCmd cmd = Checkouts.valid().build();
        JsonNode payload = json(factory.rejected(cmd, CheckoutId.newId(), List.of(
                RejectionReason.checkout(RejectionCode.INVALID_REQUEST),
                RejectionReason.store(RejectionCode.STORE_CLOSED, STORE),
                RejectionReason.line(RejectionCode.UNKNOWN_SKU, STORE, "TS-M")), NOW));
        assertThat(ContractSchemas.validate("CheckoutRejected", payload)).isEmpty();
        assertThat(payload.get("reasons").get(0).has("storeId")).isFalse();
        assertThat(payload.get("reasons").get(0).has("sku")).isFalse();
        assertThat(payload.get("checkoutId").asText()).isNotBlank();
    }

    @Test
    @DisplayName("CONTENT_MISMATCH validates and has no checkoutId")
    void mismatch() throws Exception {
        JsonNode payload = json(factory.contentMismatch(Checkouts.valid().build(), NOW));
        assertThat(ContractSchemas.validate("CheckoutRejected", payload)).isEmpty();
        assertThat(payload.has("checkoutId")).isFalse();
        assertThat(payload.get("reasons").get(0).get("code").asText()).isEqualTo("CONTENT_MISMATCH");
    }

    @Test
    @DisplayName("PlaceCheckout: the sample the consumer test uses is valid; a SKU with NUL or over 100 code points is not")
    void placeCheckoutSample() throws Exception {
        String sample = com.dotran.oms.order.infrastructure.message.PlaceCheckoutConsumerTestAccess.sample();
        assertThat(ContractSchemas.validate("PlaceCheckout", mapper.readTree(sample))).isEmpty();
        assertThat(ContractSchemas.validate("PlaceCheckout", mapper.readTree(sample.replace("\"TS-M\"",
                "\"TS\\u0000M\"")))).isNotEmpty();
        assertThat(ContractSchemas.validate("PlaceCheckout", mapper.readTree(sample.replace("\"TS-M\"",
                "\"" + "X".repeat(101) + "\"")))).isNotEmpty();
        assertThat(ContractSchemas.validate("PlaceCheckout", mapper.readTree(sample.replace("\"TS-M\"",
                "\"   \"")))).isNotEmpty();
        assertThat(ContractSchemas.validate("PlaceCheckout", mapper.readTree(sample.replace("\"TS-M\"",
                "\"A B\"")))).isEmpty();
        assertThat(ContractSchemas.validate("PlaceCheckout", mapper.readTree(sample.replace("\"TS-M\"",
                "\"\\u3000\"")))).isNotEmpty();
    }

    /** The consumer sample with {@code field} (a JSON string inside delivery) added or replaced by {@code value}. */
    private JsonNode sampleWith(String field, String value) throws Exception {
        JsonNode node = mapper.readTree(
                com.dotran.oms.order.infrastructure.message.PlaceCheckoutConsumerTestAccess.sample());
        com.fasterxml.jackson.databind.node.ObjectNode delivery =
                (com.fasterxml.jackson.databind.node.ObjectNode) node.get("delivery");
        com.fasterxml.jackson.databind.node.ObjectNode target = "recipientName".equals(field) || "phone".equals(field)
                ? delivery : (com.fasterxml.jackson.databind.node.ObjectNode) delivery.get("address");
        target.put(field, value);
        return node;
    }

    @Test
    @DisplayName("PlaceCheckout delivery: caps in code points, NUL refused, blank = Character.isWhitespace")
    void placeCheckoutDelivery() throws Exception {
        String[] fields = {"line1", "line2", "ward", "district", "city", "postalCode", "recipientName", "phone"};
        int[] max = {255, 255, 100, 100, 100, 20, 255, 32};
        boolean[] required = {true, false, false, false, true, false, true, true};
        String emoji = "\uD83D\uDE00";
        for (int i = 0; i < fields.length; i++) {
            String f = fields[i];
            assertThat(ContractSchemas.validate("PlaceCheckout", sampleWith(f, "a".repeat(max[i])))).as(f).isEmpty();
            assertThat(ContractSchemas.validate("PlaceCheckout", sampleWith(f, emoji.repeat(max[i])))).as(f).isEmpty();
            assertThat(ContractSchemas.validate("PlaceCheckout", sampleWith(f, "a".repeat(max[i] + 1)))).as(f)
                    .isNotEmpty();
            assertThat(ContractSchemas.validate("PlaceCheckout", sampleWith(f, emoji.repeat(max[i] + 1)))).as(f)
                    .isNotEmpty();
            assertThat(ContractSchemas.validate("PlaceCheckout", sampleWith(f, "a\u0000b"))).as(f).isNotEmpty();
            if (required[i]) {
                for (String blank : new String[]{"", " ", "\u3000", "\u001F", "\t\u2028"}) {
                    assertThat(ContractSchemas.validate("PlaceCheckout", sampleWith(f, blank))).as(f).isNotEmpty();
                }
                assertThat(ContractSchemas.validate("PlaceCheckout", sampleWith(f, "\u00A0"))).as(f).isEmpty();
            } else {
                assertThat(ContractSchemas.validate("PlaceCheckout", sampleWith(f, ""))).as(f).isEmpty();
            }
        }
    }

    @Test
    @DisplayName("PlaceCheckout note: the schema and the validator accept and refuse the same notes")
    void placeCheckoutNote() throws Exception {
        String emoji = "\uD83D\uDE00";
        for (String note : new String[]{"x", " no ice ", "a\nb", "a".repeat(100), emoji.repeat(100), "\u00A0"}) {
            assertThat(ContractSchemas.validate("PlaceCheckout", sampleWithNote(note))).as(note).isEmpty();
            assertThat(validatorAccepts(note)).as(note).isTrue();
        }
        for (String note : new String[]{"", " ", "\u3000", "\u001F", "\t\u2028", "a".repeat(101), emoji.repeat(101),
                "a\u0000b"}) {
            assertThat(ContractSchemas.validate("PlaceCheckout", sampleWithNote(note))).as(note).isNotEmpty();
            assertThat(validatorAccepts(note)).as(note).isFalse();
        }
        // The schema's words, not its pattern, refuse a lone surrogate: only the validator can.
        assertThat(validatorAccepts("a\uD800")).isFalse();
    }

    private static boolean validatorAccepts(String note) {
        return new PlaceCheckoutValidator(new CheckoutProperties(Duration.ofMinutes(10), Duration.ofSeconds(30),
                Duration.ofSeconds(20))).validate(Checkouts.valid().stores(List.of(Checkouts.store(Checkouts.STORE,
                Checkouts.line("TS-M", note)))).build(), Checkouts.NOW).isEmpty();
    }

    private JsonNode sampleWithNote(String note) throws Exception {
        JsonNode node = mapper.readTree(
                com.dotran.oms.order.infrastructure.message.PlaceCheckoutConsumerTestAccess.sample());
        ((com.fasterxml.jackson.databind.node.ObjectNode) node.at("/stores/0/lines/0")).put("note", note);
        return node;
    }

    @Test
    @DisplayName("DELIVERY_FEE_CHANGED carries the current fee as a plain number and its currency; other reasons have no fee")
    void feeChanged() throws Exception {
        JsonNode payload = json(factory.rejected(Checkouts.valid().build(), CheckoutId.newId(), List.of(
                RejectionReason.store(RejectionCode.STORE_CLOSED, STORE),
                RejectionReason.feeChanged(STORE, new DeliveryFee(new BigDecimal("3E+4"), "VND"))), NOW));
        assertThat(ContractSchemas.validate("CheckoutRejected", payload)).isEmpty();
        assertThat(payload.at("/reasons/1/deliveryFee").toString()).isEqualTo("{\"amount\":30000,\"currency\":\"VND\"}");
        assertThat(payload.get("reasons").get(0).has("deliveryFee")).isFalse();
    }
}
