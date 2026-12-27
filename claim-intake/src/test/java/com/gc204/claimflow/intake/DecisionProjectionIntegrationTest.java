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
class DecisionProjectionIntegrationTest {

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
        awaitListenerAssignment("claim-intake-decisions");
    }

    @Test
    void approvalAndDenialEventsUpdateClaimViewOncePerEvent() throws Exception {
        UUID approvedClaimId = submitClaim("POL-100");
        UUID deniedClaimId = submitClaim("POL-200");

        String approved = decisionEvent(
                UUID.randomUUID(), approvedClaimId, "claim.approved",
                Map.of("decisionId", UUID.randomUUID().toString(),
                        "payableAmountCents", 4000,
                        "ruleTrace", java.util.List.of("POLICY_EXISTS", "POLICY_ACTIVE",
                                "WITHIN_COVERAGE", "ABOVE_DEDUCTIBLE")));
        String denied = decisionEvent(
                UUID.randomUUID(), deniedClaimId, "claim.denied",
                Map.of("decisionId", UUID.randomUUID().toString(),
                        "reasonCode", "POLICY_LAPSED",
                        "ruleTrace", java.util.List.of("POLICY_EXISTS", "POLICY_ACTIVE")));
        send(approvedClaimId, approved);
        send(approvedClaimId, approved);
        send(deniedClaimId, denied);

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT decision_outcome FROM claim_view WHERE claim_id = ?",
                    String.class,
                    approvedClaimId)).isEqualTo("APPROVED");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT decision_outcome FROM claim_view WHERE claim_id = ?",
                    String.class,
                    deniedClaimId)).isEqualTo("DENIED");
        });

        assertThat(jdbcTemplate.queryForObject(
                "SELECT payable_amount_cents FROM claim_view WHERE claim_id = ?",
                Long.class,
                approvedClaimId)).isEqualTo(4000L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT reason_code FROM claim_view WHERE claim_id = ?",
                String.class,
                deniedClaimId)).isEqualTo("POLICY_LAPSED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inbox WHERE consumer_name = 'claim-intake-decisions'",
                Integer.class)).isEqualTo(2);
    }

    private UUID submitClaim(String policyNumber) {
        ClaimRequest request = new ClaimRequest();
        request.setPolicyNumber(policyNumber);
        request.setClaimantName("Synthetic Claimant");
        request.setIncidentDate(java.time.LocalDate.parse("2026-12-20"));
        request.setClaimedAmountCents(5000);
        request.setDescription("Synthetic collision");
        return claimService.submit(UUID.randomUUID().toString(), request).claim().id();
    }

    private void awaitListenerAssignment(String listenerId) {
        Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            MessageListenerContainer container = listenerRegistry.getListenerContainer(listenerId);
            assertThat(container).isNotNull();
            assertThat(container.getAssignedPartitions()).isNotEmpty();
        });
    }

    private String decisionEvent(UUID eventId, UUID claimId, String eventType, Map<String, Object> payload)
            throws Exception {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId.toString());
        envelope.put("eventType", eventType);
        envelope.put("eventVersion", 1);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("claimId", claimId.toString());
        envelope.put("correlationId", "test-correlation");
        envelope.put("payload", payload);
        return objectMapper.writeValueAsString(envelope);
    }

    private void send(UUID claimId, String event) throws Exception {
        kafkaTemplate.send(
                event.contains("\"claim.approved\"") ? "claim.approved" : "claim.denied",
                claimId.toString(),
                event).get();
    }
}
