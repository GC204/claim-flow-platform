package com.gc204.claimflow.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import com.gc204.claimflow.payment.service.DemoFault;
import com.gc204.claimflow.payment.service.PaymentReservationService;
import com.gc204.claimflow.payment.service.PaymentCompletionService;
import com.gc204.claimflow.payment.service.SyntheticLedgerService;
import com.gc204.claimflow.payment.model.ApprovedPayment;
import com.gc204.claimflow.payment.model.PaymentRecord;
import com.gc204.claimflow.payment.model.LedgerEntry;
import com.gc204.claimflow.payment.model.LedgerPort;
import com.gc204.claimflow.payment.kafka.PaymentOutboxRelay;
import com.gc204.claimflow.payment.exception.TransientProcessingException;

@SpringBootTest(properties = {
    "claimflow.payment.demo-fault.enabled=true",
    "claimflow.payment.stale-after=PT30S",
    "claimflow.outbox.fixed-delay-ms=300000"
})
@AutoConfigureMockMvc
@Import(PaymentIntegrationTest.LedgerFaultConfiguration.class)
class PaymentIntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("payment")
            .withUsername("claimflow")
            .withPassword("claimflow");

    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.2");

    static {
        POSTGRES.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private KafkaAdmin kafkaAdmin;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DemoFault demoFault;

    @Autowired
    private TestLedgerPort testLedgerPort;

    @Autowired
    private PaymentReservationService reservationService;

    @Autowired
    private SyntheticLedgerService syntheticLedgerService;

    @Autowired
    private PaymentOutboxRelay outboxRelay;

    @BeforeEach
    void clearPaymentState() {
        demoFault.disarm();
        testLedgerPort.reset();
        jdbcTemplate.update("TRUNCATE TABLE ledger_entries, dead_letters, inbox, outbox, payments");
    }

    @Test
    void sameApprovalDeliveredFiveTimesCreatesOnePaymentAndLedgerEntry() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String event = approvedEvent(eventId, claimId, "normal", 5000);
        long lastOffset = -1;
        for (int i = 0; i < 5; i++) {
            lastOffset = sendApproved(event, claimId);
        }

        awaitPaymentStatus(claimId, "COMPLETED");
        awaitInboxCount(eventId, 1);
        awaitConsumerOffset(lastOffset);
        assertThat(count("payments")).isEqualTo(1);
        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void differentApprovalEventIdsForOneClaimReuseThePaymentAndLedger() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID firstEventId = UUID.randomUUID();
        UUID secondEventId = UUID.randomUUID();
        sendApproved(approvedEvent(firstEventId, claimId, "normal", 5000), claimId);
        awaitPaymentStatus(claimId, "COMPLETED");

        sendApproved(approvedEvent(secondEventId, claimId, "normal", 5000), claimId);
        awaitInboxCount(secondEventId, 1);

        assertThat(count("payments")).isEqualTo(1);
        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
        assertThat(count("inbox")).isEqualTo(2);
    }

    @Test
    void pendingRedeliveryResumesWithNoInboxUntilCompletionAndReusesLedgerEntry() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        PaymentRecord pending = reservationService.reserve(
                new ApprovedPayment(eventId, claimId, "pending-redelivery", 5000));
        assertThat(pending.status()).isEqualTo("PENDING");
        assertThat(count("inbox")).isZero();
        syntheticLedgerService.post(pending);
        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(count("inbox")).isZero();

        sendApproved(approvedEvent(eventId, claimId, "pending-redelivery", 5000), claimId);
        awaitPaymentStatus(claimId, "COMPLETED");
        awaitInboxCount(eventId, 1);

        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void failureAfterLedgerCommitRetriesAndCompletesWithoutSecondLedgerPost() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        sendApproved(approvedEvent(eventId, claimId, "fail-after-ledger-once", 5000), claimId);

        awaitPaymentStatus(claimId, "COMPLETED");
        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(count("dead_letters")).isZero();
        assertThat(count("inbox")).isEqualTo(1);
    }

    @Test
    void zeroRowCompletionDoesNotWriteAnotherCompletedEvent() throws Exception {
        UUID claimId = UUID.randomUUID();
        sendApproved(approvedEvent(UUID.randomUUID(), claimId, "normal", 5000), claimId);
        awaitPaymentStatus(claimId, "COMPLETED");

        sendApproved(approvedEvent(UUID.randomUUID(), claimId, "normal", 5000), claimId);
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(count("inbox")).isEqualTo(2));

        assertThat(count("payments")).isEqualTo(1);
        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void poisonApprovalIsStoredAndPublishedBeforeAnyPaymentIsReserved() throws Exception {
        UUID claimId = UUID.randomUUID();
        sendRaw("not-json", claimId);

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(count("dead_letters")).isEqualTo(1));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT attempts FROM dead_letters WHERE payload = ?",
                Integer.class,
                "not-json")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT failure_type FROM dead_letters WHERE payload = ?",
                String.class,
                "not-json")).isEqualTo("POISON");
        assertThat(count("payments")).isZero();
        assertThat(count("ledger_entries")).isZero();
        assertDltContains("not-json");

        MvcResult response = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/ops/dead-letters"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = objectMapper.readTree(response.getResponse().getContentAsString());
        assertThat(body.path("unreplayedCount").asInt()).isEqualTo(1);
    }

    @Test
    void transientLedgerFailureThatRecoversDoesNotCreateDeadLetter() throws Exception {
        UUID claimId = UUID.randomUUID();
        sendApproved(approvedEvent(UUID.randomUUID(), claimId, "transient-before-ledger", 5000), claimId);

        awaitPaymentStatus(claimId, "COMPLETED");
        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(count("dead_letters")).isZero();
    }

    @Test
    void exhaustedTransientFailureLeavesPendingAndReplayCompletesOnlyOnce() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        sendApproved(approvedEvent(eventId, claimId, "exhaust-after-ledger", 5000), claimId);

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(countBy("dead_letters", "event_id", eventId)).isEqualTo(1));
        assertThat(paymentStatus(claimId)).isEqualTo("PENDING");
        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(countBy("inbox", "event_id", eventId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT attempts FROM dead_letters WHERE event_id = ?",
                Integer.class,
                eventId)).isEqualTo(5);

        UUID deadLetterId = jdbcTemplate.queryForObject(
                "SELECT id FROM dead_letters WHERE event_id = ?",
                (rs, rowNum) -> rs.getObject(1, UUID.class),
                eventId);
        mockMvc.perform(post("/ops/dead-letters/{id}/replay", deadLetterId))
                .andExpect(status().isAccepted());
        awaitPaymentStatus(claimId, "COMPLETED");

        mockMvc.perform(post("/ops/dead-letters/{id}/replay", deadLetterId))
                .andExpect(status().isAccepted());
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT replayed_at FROM dead_letters WHERE id = ?",
                        Timestamp.class,
                        deadLetterId)).isNotNull());

        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
        assertThat(countBy("inbox", "event_id", eventId)).isEqualTo(1);
    }

    @Test
    void staleRecoveryCompletesRowsWithAndWithoutAnExistingLedgerEntry() throws Exception {
        UUID withLedgerClaim = UUID.randomUUID();
        UUID withoutLedgerClaim = UUID.randomUUID();
        UUID withLedgerPayment = insertStalePending(withLedgerClaim, UUID.randomUUID(), 5000);
        UUID withoutLedgerPayment = insertStalePending(withoutLedgerClaim, UUID.randomUUID(), 7000);
        seedLedgerEntry(withLedgerPayment, withLedgerClaim, 5000);

        mockMvc.perform(post("/ops/payments/recover-stale"))
                .andExpect(status().isOk());

        awaitPaymentStatus(withLedgerClaim, "COMPLETED");
        awaitPaymentStatus(withoutLedgerClaim, "COMPLETED");
        assertThat(count("ledger_entries")).isEqualTo(2);
        assertThat(count("outbox")).isEqualTo(2);
        assertThat(count("inbox")).isEqualTo(2);
    }

    @Test
    void demoFaultFiresOnceAfterLedgerCommitThenDisarmsForRetry() throws Exception {
        UUID claimId = UUID.randomUUID();
        demoFault.arm();
        sendApproved(approvedEvent(UUID.randomUUID(), claimId, "demo-fault", 5000), claimId);

        awaitPaymentStatus(claimId, "COMPLETED");
        assertThat(demoFault.failuresTriggered()).isEqualTo(1);
        assertThat(count("ledger_entries")).isEqualTo(1);
    }

    @Test
    void demoFaultOperationsCanShowAndArmTheOneShotFault() throws Exception {
        mockMvc.perform(get("/ops/payments/demo-fault"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.enabled").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.armed").value(false));

        mockMvc.perform(post("/ops/payments/demo-fault/arm"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.armed").value(true));
        assertThat(count("dead_letters")).isZero();
    }

    @Test
    void deniedClaimEventDoesNotCreatePaymentOrLedgerRows() throws Exception {
        try (AdminClient admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            admin.createTopics(java.util.List.of(
                            new org.apache.kafka.clients.admin.NewTopic("claim.denied", 1, (short) 1)))
                    .all()
                    .get(10, TimeUnit.SECONDS);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("decisionId", UUID.randomUUID().toString());
        payload.put("reasonCode", "POLICY_LAPSED");
        payload.put("ruleTrace", java.util.List.of("POLICY_EXISTS", "POLICY_ACTIVE"));
        UUID claimId = UUID.randomUUID();
        kafkaTemplate.send("claim.denied", claimId.toString(),
                        event(UUID.randomUUID(), claimId, "claim.denied", "denied", payload))
                .get(10, TimeUnit.SECONDS);

        assertThat(count("payments")).isZero();
        assertThat(count("ledger_entries")).isZero();
    }

    @Test
    void paymentOutboxCanRepublishAfterSendWithoutCreatingAnotherPayment() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        sendApproved(approvedEvent(eventId, claimId, "normal", 5000), claimId);
        awaitPaymentStatus(claimId, "COMPLETED");
        UUID completedEventId = jdbcTemplate.queryForObject(
                "SELECT event_id FROM outbox WHERE aggregate_id = ?",
                UUID.class,
                claimId);

        outboxRelay.relayPending();
        jdbcTemplate.update("UPDATE outbox SET published_at = NULL");
        outboxRelay.relayPending();
        assertPaymentCompletedCount(completedEventId, 2);

        assertThat(count("payments")).isEqualTo(1);
        assertThat(count("ledger_entries")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox WHERE published_at IS NOT NULL",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void replayOfMissingDeadLetterReturnsNotFound() throws Exception {
        mockMvc.perform(post("/ops/dead-letters/{id}/replay", UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }

    private UUID insertStalePending(UUID claimId, UUID eventId, long amountCents) {
        UUID paymentId = UUID.randomUUID();
        Instant createdAt = Instant.now().minus(Duration.ofHours(1));
        jdbcTemplate.update(
                """
                INSERT INTO payments (
                    id, claim_id, source_event_id, correlation_id, amount_cents,
                    status, ledger_ref, created_at
                ) VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?)
                """,
                paymentId,
                claimId,
                eventId,
                "recovery-" + claimId,
                amountCents,
                "pay-" + claimId,
                Timestamp.from(createdAt));
        return paymentId;
    }

    private void seedLedgerEntry(UUID paymentId, UUID claimId, long amountCents) {
        jdbcTemplate.update(
                """
                INSERT INTO ledger_entries (id, reference, payment_id, amount_cents, posted_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(),
                "pay-" + claimId,
                paymentId,
                amountCents,
                Timestamp.from(Instant.now().minusSeconds(10)));
    }

    private String approvedEvent(UUID eventId, UUID claimId, String correlationId, long amountCents)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("decisionId", UUID.randomUUID().toString());
        payload.put("payableAmountCents", amountCents);
        payload.put("ruleTrace", java.util.List.of("POLICY_EXISTS", "POLICY_ACTIVE",
                "WITHIN_COVERAGE", "ABOVE_DEDUCTIBLE"));
        return event(eventId, claimId, "claim.approved", correlationId, payload);
    }

    private String event(
            UUID eventId,
            UUID claimId,
            String eventType,
            String correlationId,
            Map<String, Object> payload) throws Exception {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId.toString());
        envelope.put("eventType", eventType);
        envelope.put("eventVersion", 1);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("claimId", claimId.toString());
        envelope.put("correlationId", correlationId);
        envelope.put("payload", payload);
        return objectMapper.writeValueAsString(envelope);
    }

    private long sendApproved(String message, UUID claimId) throws Exception {
        return kafkaTemplate.send("claim.approved", claimId.toString(), message)
                .get(10, TimeUnit.SECONDS)
                .getRecordMetadata()
                .offset();
    }

    private void sendRaw(String message, UUID claimId) throws Exception {
        kafkaTemplate.send("claim.approved", claimId.toString(), message).get(10, TimeUnit.SECONDS);
    }

    private void awaitPaymentStatus(UUID claimId, String status) {
        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(paymentStatus(claimId)).isEqualTo(status));
    }

    private String paymentStatus(UUID claimId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM payments WHERE claim_id = ?",
                String.class,
                claimId);
    }

    private void awaitInboxCount(UUID eventId, int expectedCount) {
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(countBy("inbox", "event_id", eventId)).isEqualTo(expectedCount));
    }

    private void awaitConsumerOffset(long offset) throws Exception {
        try (AdminClient admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                Map<TopicPartition, OffsetAndMetadata> offsets = admin
                        .listConsumerGroupOffsets("claim-payment-approved")
                        .partitionsToOffsetAndMetadata()
                        .get(5, TimeUnit.SECONDS);
                OffsetAndMetadata committed = offsets.get(new TopicPartition("claim.approved", 0));
                assertThat(committed).isNotNull();
                assertThat(committed.offset()).isGreaterThanOrEqualTo(offset + 1);
            });
        }
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private int countBy(String table, String column, UUID value) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?",
                Integer.class,
                value);
    }

    private void assertDltContains(String payload) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "payment-dlt-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(java.util.List.of("claim.approved.dlt"));
            Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                boolean found = false;
                for (var record : consumer.poll(Duration.ofMillis(500)).records("claim.approved.dlt")) {
                    try {
                        JsonNode body = objectMapper.readTree(record.value());
                        found |= body.path("originalPayload").asText().equals(payload)
                                || body.path("originalEnvelope").toString().contains(payload);
                    } catch (Exception exception) {
                        throw new IllegalStateException("DLT payload is not valid JSON", exception);
                    }
                }
                assertThat(found).isTrue();
            });
        }
    }

    private void assertPaymentCompletedCount(UUID eventId, int expectedCount) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "payment-completed-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(java.util.List.of("payment.completed"));
            AtomicInteger matching = new AtomicInteger();
            Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                consumer.poll(Duration.ofMillis(500)).records("payment.completed").forEach(record -> {
                    try {
                        if (eventId.toString().equals(
                                objectMapper.readTree(record.value()).path("eventId").asText())) {
                            matching.incrementAndGet();
                        }
                    } catch (Exception exception) {
                        throw new IllegalStateException("payment.completed event is not valid JSON", exception);
                    }
                });
                assertThat(matching.get()).isEqualTo(expectedCount);
            });
        }
    }

    @TestConfiguration
    static class LedgerFaultConfiguration {
        @Bean
        @Primary
        TestLedgerPort testLedgerPort(SyntheticLedgerService delegate) {
            return new TestLedgerPort(delegate);
        }
    }

    static class TestLedgerPort implements LedgerPort {
        private final SyntheticLedgerService delegate;
        private final java.util.concurrent.ConcurrentMap<String, AtomicInteger> attempts =
                new java.util.concurrent.ConcurrentHashMap<>();

        TestLedgerPort(SyntheticLedgerService delegate) {
            this.delegate = delegate;
        }

        @Override
        public LedgerEntry post(PaymentRecord payment) {
            int attempt = attempts.computeIfAbsent(
                    payment.correlationId(),
                    ignored -> new AtomicInteger()).incrementAndGet();
            String scenario = payment.correlationId();
            if ("transient-before-ledger".equals(scenario) && attempt == 1) {
                throw new TransientProcessingException("test transient ledger failure");
            }
            if ("fail-after-ledger-once".equals(scenario) && attempt == 1) {
                delegate.post(payment);
                throw new TransientProcessingException("test failure after ledger commit");
            }
            if ("exhaust-after-ledger".equals(scenario) && attempt <= 5) {
                delegate.post(payment);
                throw new TransientProcessingException("test exhausted failure after ledger commit");
            }
            return delegate.post(payment);
        }

        void reset() {
            attempts.clear();
        }
    }
}
