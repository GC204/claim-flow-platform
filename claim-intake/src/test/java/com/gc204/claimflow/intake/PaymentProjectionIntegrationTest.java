package com.gc204.claimflow.intake;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import com.gc204.claimflow.intake.api.ClaimRequest;
import com.gc204.claimflow.intake.service.ClaimService;

@SpringBootTest
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PaymentProjectionIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("intake")
            .withUsername("claimflow")
            .withPassword("claimflow");

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.2");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ClaimService claimService;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @BeforeEach
    void clearData() {
        jdbcTemplate.update("TRUNCATE TABLE inbox, outbox, claim_view, claims");
        awaitListenerAssignment("claim-intake-payments");
    }

    @Test
    void duplicatePaymentCompletedEventUpdatesClaimViewOnce() throws Exception {
        ClaimRequest request = new ClaimRequest();
        request.setPolicyNumber("POL-100");
        request.setClaimantName("Synthetic Claimant");
        request.setIncidentDate(java.time.LocalDate.parse("2026-12-20"));
        request.setClaimedAmountCents(5000);
        request.setDescription("Synthetic payment projection");
        UUID claimId = claimService.submit(UUID.randomUUID().toString(), request).claim().id();
        UUID eventId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        String event = paymentEvent(eventId, claimId, paymentId);

        kafkaTemplate.send("payment.completed", claimId.toString(), event).get();
        kafkaTemplate.send("payment.completed", claimId.toString(), event).get();

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT payment_status FROM claim_view WHERE claim_id = ?",
                        String.class,
                        claimId)).isEqualTo("COMPLETED"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT payment_id FROM claim_view WHERE claim_id = ?",
                UUID.class,
                claimId)).isEqualTo(paymentId);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT ledger_ref FROM claim_view WHERE claim_id = ?",
                String.class,
                claimId)).isEqualTo("pay-" + claimId);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT paid_at FROM claim_view WHERE claim_id = ?",
                java.sql.Timestamp.class,
                claimId)).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inbox WHERE consumer_name = 'claim-intake-payments' AND event_id = ?",
                Integer.class,
                eventId)).isEqualTo(1);
    }

    private String paymentEvent(UUID eventId, UUID claimId, UUID paymentId) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("paymentId", paymentId.toString());
        payload.put("ledgerRef", "pay-" + claimId);
        payload.put("amountCents", 4000);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId.toString());
        envelope.put("eventType", "payment.completed");
        envelope.put("eventVersion", 1);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("claimId", claimId.toString());
        envelope.put("correlationId", "payment-projection-test");
        envelope.put("payload", payload);
        return objectMapper.writeValueAsString(envelope);
    }

    private void awaitListenerAssignment(String listenerId) {
        Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            MessageListenerContainer container = listenerRegistry.getListenerContainer(listenerId);
            assertThat(container).isNotNull();
            assertThat(container.getAssignedPartitions()).isNotEmpty();
        });
    }
}
