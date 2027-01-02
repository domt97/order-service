package com.dotran.oms.order.support;

import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.order.application.client.DeliveryPartnerClient;
import com.dotran.oms.order.application.client.OrderQuoteClient;
import com.dotran.oms.order.application.config.AcceptanceProperties;
import com.dotran.oms.order.application.config.CheckoutProperties;
import com.dotran.oms.order.application.config.StockSagaProperties;
import com.dotran.oms.order.application.dto.quote.QuoteResult;
import com.dotran.oms.order.application.event.CheckoutReplyFactory;
import com.dotran.oms.order.application.event.StockCommandFactory;
import com.dotran.oms.order.application.service.checkout.CheckoutTransactions;
import com.dotran.oms.order.application.service.checkout.PlaceCheckoutService;
import com.dotran.oms.order.application.service.checkout.PlaceCheckoutValidator;
import com.dotran.oms.order.application.service.checkout.PlacementPlanner;
import com.dotran.oms.order.application.service.checkout.DeliveryFeeCheck;
import com.dotran.oms.order.application.service.checkout.QuoteReasonMapper;
import com.dotran.oms.order.infrastructure.config.MessagingConfig;
import com.dotran.oms.order.infrastructure.message.PlaceCheckoutConsumer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Base of the integration tests: one Postgres 16 container for the whole run (wal_level=logical, for {@link WalSlot}),
 * Flyway with the settings of application.yaml (on the application DataSource) into schema {@code orders}, the JPA
 * slice plus the persistence adapters, the checkout, stock saga and store order services and the consumers. The
 * order-quote client is a stub the test sets ({@link #quotes}). No Kafka, no scheduler. Tests run without a surrounding
 * transaction (each call commits); every table is truncated before each test.
 */
@DataJpaTest(showSql = false, properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.jpa.show-sql=false",
        "spring.jpa.properties.hibernate.show_sql=false",
        // The jobs' services are called by the tests (no scheduler in this slice): no startup grace.
        "app.stock.startup-grace=PT0S",
        "app.delivery-quotes.enabled=true",
        // Every run looks for accepted orders without a delivery.
        "app.delivery.job.missing-delay=PT0S"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(PostgresIT.Config.class)
public abstract class PostgresIT {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("orders")
            .withUsername("postgres")
            .withPassword("postgres")
            // wal_level=logical: the outbox ITs read the WAL with a test_decoding slot (WalSlot), as Debezium would.
            // withCommand replaces the image default, so keep fsync=off.
            .withCommand("postgres", "-c", "fsync=off", "-c", "wal_level=logical");

    static {
        // Started once per JVM, stopped by Testcontainers' Ryuk at the end of the run.
        POSTGRES.start();
    }

    /** The shared container, for the full-application tests (ManagementPortIT). */
    public static PostgreSQLContainer<?> postgres() {
        return POSTGRES;
    }

    /** The JDBC URL into schema {@code orders}. */
    public static String ordersUrl() {
        return POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=orders";
    }

    /**
     * The delivery partner of the tests: delivers everywhere for 25,000 of the store's currency and answers a booking with
     * {@link StubPartner#answer}; reset before each test.
     */
    protected static volatile StubPartner partner;

    /** What the stub order-quote client answers; reset to "open store" before each test. */
    protected static volatile StubQuotes quotes;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        String url = POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?")
                + "currentSchema=orders";
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected TransactionTemplate tx;

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE TABLE order_transitions, order_lines, orders, store_day_counters, checkouts, outbox_events, "
                + "store_access, delivery_quotes, deliveries");
        partner = new StubPartner();
        quotes = new StubQuotes((store) -> StubQuotes.open());
    }

    /** Runs {@code work} in one committed transaction. A zero-argument lambda lets AssertJ pick the right overload. */
    protected <T> T inTx(java.util.function.Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    /** The signed-in OWNER of the store-order tests: an active all-stores {@code store_access} row per merchant used. */
    protected static final com.dotran.oms.core.domain.id.UserId OWNER = com.dotran.oms.core.domain.id.UserId.of("kc-owner");

    /** Grants {@link #OWNER} the merchant of {@code ref} (idempotent) and returns it. */
    protected com.dotran.oms.core.domain.id.UserId ownerOf(com.dotran.oms.order.application.command.order.StoreOrderRef ref) {
        return ownerOf(ref.merchantId());
    }

    protected com.dotran.oms.core.domain.id.UserId ownerOf(com.dotran.oms.core.domain.id.MerchantId merchantId) {
        grantAccess(OWNER.getValue(), merchantId.getValue(), "OWNER", true, true);
        return OWNER;
    }

    /** A {@code store_access} row as the consumer writes it (idempotent per user and merchant); returns its member id. */
    protected UUID grantAccess(String userId, UUID merchantId, String role, boolean allStores, boolean active,
                               UUID... stores) {
        UUID memberId = UUID.randomUUID();
        jdbc.update("INSERT INTO store_access (member_id, user_id, merchant_id, role, all_stores, store_ids, active, "
                + "version, updated_at) VALUES (?, ?, ?, ?, ?, CAST(? AS uuid[]), ?, 0, now()) "
                + "ON CONFLICT (user_id, merchant_id) DO NOTHING", memberId, userId, merchantId, role, allStores,
                "{" + String.join(",", java.util.Arrays.stream(stores).map(UUID::toString).toList()) + "}", active);
        return memberId;
    }

    protected int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private static volatile boolean frozen;

    /** Stops the database server: a connection stays open, but nothing answers. Always followed by {@link #unfreeze}. */
    protected static void freeze() {
        frozen = true;
        POSTGRES.getDockerClient().pauseContainerCmd(POSTGRES.getContainerId()).exec();
    }

    /** Does nothing when the server is running, so that it never hides the failure of a test that did not freeze it. */
    protected static void unfreeze() {
        if (frozen) {
            frozen = false;
            POSTGRES.getDockerClient().unpauseContainerCmd(POSTGRES.getContainerId()).exec();
        }
    }

    /** Takes every booking until a test says otherwise, and remembers the calls. */
    public static final class StubPartner {

        public volatile Function<DeliveryPartnerClient.Booking, DeliveryPartnerClient.BookingAnswer> answer =
                b -> new DeliveryPartnerClient.Booked("REF-" + b.orderNumber());
        public final List<DeliveryPartnerClient.Booking> bookings = new java.util.concurrent.CopyOnWriteArrayList<>();

        DeliveryPartnerClient.BookingAnswer book(DeliveryPartnerClient.Booking booking) {
            bookings.add(booking);
            return answer.apply(booking);
        }
    }

    /** A settable order-quote answer per store id. */
    public static final class StubQuotes implements OrderQuoteClient {

        private final Function<UUID, QuoteResult> answer;

        public StubQuotes(Function<UUID, QuoteResult> answer) {
            this.answer = answer;
        }

        public static QuoteResult open() {
            return new QuoteResult.Ok(new com.dotran.oms.order.application.dto.quote.OrderQuote("ACTIVE", "VND", true,
                    List.of(), List.of(), "HCM01", "Asia/Ho_Chi_Minh", java.time.LocalDate.of(2026, 11, 16), null, false, null, null, null));
        }

        @Override
        public QuoteResult quote(UUID merchantId, UUID storeId, List<String> skus, Duration timeLeft) {
            return answer.apply(storeId);
        }
    }

    @TestConfiguration
    @ComponentScan(basePackages = "com.dotran.oms.order.infrastructure.persistence")
    @EnableConfigurationProperties({CheckoutProperties.class, StockSagaProperties.class, AcceptanceProperties.class,
            com.dotran.oms.order.application.config.DeliveryQuoteProperties.class,
            com.dotran.oms.order.application.config.DeliveryProperties.class})
    @Import({CheckoutTransactions.class, PlaceCheckoutService.class, PlaceCheckoutValidator.class,
            QuoteReasonMapper.class, DeliveryFeeCheck.class, PlacementPlanner.class, CheckoutReplyFactory.class, StockCommandFactory.class,
            PlaceCheckoutConsumer.class, MessagingConfig.class, MdcProperties.class, MdcPropagation.class,
            com.dotran.oms.order.application.service.stock.StockSagaTransactions.class,
            com.dotran.oms.order.application.service.stock.StockReplyService.class,
            com.dotran.oms.order.application.service.stock.ReserveTimeoutService.class,
            com.dotran.oms.order.application.service.stock.StockCommandResendService.class,
            com.dotran.oms.order.infrastructure.message.StockReplyConsumers.class,
            com.dotran.oms.order.infrastructure.metrics.MicrometerSagaMetrics.class,
            com.dotran.oms.order.application.service.checkout.ExpireCheckoutService.class,
            com.dotran.oms.order.infrastructure.metrics.MicrometerCheckoutMetrics.class,
            com.dotran.oms.order.application.service.order.StoreOrderQueryService.class,
            com.dotran.oms.order.application.service.order.CustomerOrderQueryService.class,
            com.dotran.oms.order.application.service.order.CancelOrderService.class,
            com.dotran.oms.order.application.service.order.AcceptOrderService.class,
            com.dotran.oms.order.application.service.order.RejectOrderService.class,
            com.dotran.oms.order.application.service.order.AdvanceOrderService.class,
            com.dotran.oms.order.application.service.order.OrderDecisionTransactions.class,
            com.dotran.oms.order.application.service.order.RejectOverdueOrdersService.class,
            com.dotran.oms.order.application.service.access.StoreAccessService.class,
            com.dotran.oms.order.infrastructure.message.MerchantMemberChangedConsumer.class,
            com.dotran.oms.order.infrastructure.metrics.MicrometerMemberProjectionMetrics.class,
            com.dotran.oms.order.application.service.access.StoreAccessGuard.class,
            com.dotran.oms.order.infrastructure.metrics.MicrometerStoreAccessMetrics.class,
            com.dotran.oms.order.application.service.delivery.QuoteDeliveryService.class,
            com.dotran.oms.order.application.service.delivery.PurgeDeliveryQuotesService.class,
            com.dotran.oms.order.application.service.delivery.DeliveryQuoteTransactions.class,
            com.dotran.oms.order.infrastructure.metrics.MicrometerDeliveryQuoteMetrics.class,
            com.dotran.oms.order.application.service.delivery.DeliveryBookings.class,
            com.dotran.oms.order.application.service.delivery.DeliveryBookingTransactions.class,
            com.dotran.oms.order.application.service.delivery.BookDeliveriesService.class,
            com.dotran.oms.order.application.service.delivery.ApplyDeliveryReportService.class,
            com.dotran.oms.order.infrastructure.metrics.MicrometerDeliveryMetrics.class})
    static class Config {

        @Bean
        io.micrometer.core.instrument.MeterRegistry meterRegistry() {
            return new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        com.dotran.oms.order.application.support.Pause pause() {
            return duration -> Thread.sleep(duration.toMillis());
        }

        @Bean
        DeliveryPartnerClient deliveryPartner() {
            return new DeliveryPartnerClient() {
                @Override
                public boolean configured() {
                    return true;
                }

                @Override
                public Answer quote(com.dotran.oms.order.application.dto.quote.StoreAddress pickUp,
                                    com.dotran.oms.order.application.command.checkout.PlaceCheckoutCmd.Address dropOff,
                                    String currency, Duration timeLeft) {
                    return new Fee(new com.dotran.oms.order.domain.valueobject.DeliveryFee(
                            new java.math.BigDecimal("25000"), currency));
                }

                @Override
                public BookingAnswer book(Booking booking, Duration timeLeft) {
                    return partner.book(booking);
                }
            };
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().registerModule(new JavaTimeModule());
        }

        @Bean
        OrderQuoteClient orderQuoteClient() {
            // Delegates to the test's current stub.
            return (merchantId, storeId, skus, timeLeft) -> quotes.quote(merchantId, storeId, skus, timeLeft);
        }

        @Bean
        TransactionTemplate transactionTemplate(PlatformTransactionManager manager) {
            return new TransactionTemplate(manager);
        }
    }
}
