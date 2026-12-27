package com.gc204.claimflow.adjudication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import com.gc204.claimflow.adjudication.service.AdjudicationService;
import com.gc204.claimflow.adjudication.model.ClaimReceivedProcessor;
import com.gc204.claimflow.adjudication.exception.TransientProcessingException;

@SpringBootTest
@AutoConfigureMockMvc
@Import(AdjudicationIntegrationTest.TransientFailureConfiguration.class)
class AdjudicationIntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("adjudication")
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
    private ObjectMapper objectMapper;

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void clearProcessingState() {
        jdbcTemplate.update("TRUNCATE TABLE outbox, dead_letters, inbox, decisions");
    }

    @Test
    void activePolicyApprovesAndPublishesPayableAmount() throws Exception {
        UUID claimId = UUID.randomUUID();
        sendClaim(claimId, UUID.randomUUID(), "POL-100", 5000, "normal");

        awaitDecision(claimId);
        assertThat(decisionOutcome(claimId)).isEqualTo("APPROVED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT payable_amount_cents FROM decisions WHERE claim_id = ?",
                Long.class,
                claimId)).isEqualTo(4000L);

        JsonNode event = outboxEvent(claimId);
        assertThat(event.get("eventType").asText()).isEqualTo("claim.approved");
        assertThat(event.at("/payload/payableAmountCents").asLong()).isEqualTo(4000L);
        assertThat(event.at("/payload/ruleTrace").size()).isEqualTo(4);
    }

    @Test
    void policyFailuresEmitDenialsInPrecedenceOrder() throws Exception {
        assertDenial("POL-MISSING", 5000, "POLICY_NOT_FOUND");
        assertDenial("POL-200", 5000, "POLICY_LAPSED");
        assertDenial("POL-100", 200000, "OVER_LIMIT");
        assertDenial("POL-100", 500, "BELOW_DEDUCTIBLE");
    }

    @Test
    void lapsedPolicyWinsWhenAmountAlsoExceedsLimitAndIsBelowDeductible() throws Exception {
        UUID claimId = UUID.randomUUID();
        sendClaim(claimId, UUID.randomUUID(), "POL-200", 5000, "normal");
        awaitDecision(claimId);

        assertThat(decisionReason(claimId)).isEqualTo("POLICY_LAPSED");
        String traceJson = jdbcTemplate.queryForObject(
                "SELECT rule_trace::text FROM decisions WHERE claim_id = ?",
                String.class,
                claimId);
        JsonNode trace = objectMapper.readTree(traceJson);
        assertThat(trace.toString()).isEqualTo("[\"POLICY_EXISTS\",\"POLICY_ACTIVE\"]");
    }

    @Test
    void repeatedEventAndSecondEventIdCreateOneDecision() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        sendClaim(claimId, eventId, "POL-100", 5000, "normal");
        sendClaim(claimId, eventId, "POL-100", 5000, "normal");
        awaitInboxCount(eventId, 1);
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM outbox WHERE aggregate_id = ?",
                        Integer.class,
                        claimId)).isEqualTo(1));

        UUID secondEventId = UUID.randomUUID();
        sendClaim(claimId, secondEventId, "POL-100", 5000, "normal");
        awaitInboxCount(secondEventId, 1);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM decisions WHERE claim_id = ?",
                Integer.class,
                claimId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox WHERE aggregate_id = ?",
                Integer.class,
                claimId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inbox WHERE consumer_name = 'claim-adjudication'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void poisonMessageIsPersistedAndPublishedToDltWithoutDecision() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String poison = claimEvent(claimId, eventId, "POL-100", 5000, "normal")
                .replace("\"claimantName\":\"Synthetic Claimant\",", "");
        sendRaw(poison, claimId);

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM dead_letters",
                        Integer.class)).isEqualTo(1));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM decisions WHERE claim_id = ?",
                Integer.class,
                claimId)).isZero();
        assertDltContains(eventId.toString());

        MvcResult response = mockMvc.perform(get("/ops/dead-letters"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode result = objectMapper.readTree(response.getResponse().getContentAsString());
        assertThat(result.get("unreplayedCount").asInt()).isEqualTo(1);
        assertThat(result.get("deadLetters").get(0).get("failureType").asText()).isEqualTo("POISON");
    }

    @Test
    void transientFailureRetriesAndSucceedsWithoutDeadLetter() throws Exception {
        UUID claimId = UUID.randomUUID();
        sendClaim(claimId, UUID.randomUUID(), "POL-100", 5000, "retry-once");

        awaitDecision(claimId);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dead_letters",
                Integer.class)).isZero();
        assertThat(decisionOutcome(claimId)).isEqualTo("APPROVED");
    }

    @Test
    void replayRepublishesOriginalEnvelopeAndMarksDeadLetterReplayed() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        sendClaim(claimId, eventId, "POL-100", 5000, "retry-after-commit");
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM dead_letters WHERE event_id = ?",
                        Integer.class,
                        eventId)).isEqualTo(1));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT attempts FROM dead_letters WHERE event_id = ?",
                Integer.class,
                eventId)).isEqualTo(5);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT failure_type FROM dead_letters WHERE event_id = ?",
                String.class,
                eventId)).isEqualTo("TRANSIENT");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM decisions WHERE claim_id = ?",
                Integer.class,
                claimId)).isEqualTo(1);
        UUID deadLetterId = jdbcTemplate.queryForObject(
                "SELECT id FROM dead_letters WHERE event_id = ?",
                (rs, rowNum) -> rs.getObject(1, UUID.class),
                eventId);
        mockMvc.perform(post("/ops/dead-letters/{id}/replay", deadLetterId))
                .andExpect(status().isAccepted());

        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT replayed_at FROM dead_letters WHERE id = ?",
                        java.sql.Timestamp.class,
                        deadLetterId)).isNotNull());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM decisions WHERE claim_id = ?",
                Integer.class,
                claimId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT source_event_id FROM decisions WHERE claim_id = ?",
                UUID.class,
                claimId)).isEqualTo(eventId);
    }

    @Test
    void replayOfMissingDeadLetterReturnsNotFound() throws Exception {
        mockMvc.perform(post("/ops/dead-letters/{id}/replay", UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }

    private void assertDenial(String policyNumber, long amountCents, String reason) throws Exception {
        UUID claimId = UUID.randomUUID();
        sendClaim(claimId, UUID.randomUUID(), policyNumber, amountCents, "normal");
        awaitDecision(claimId);

        assertThat(decisionOutcome(claimId)).isEqualTo("DENIED");
        assertThat(decisionReason(claimId)).isEqualTo(reason);
        JsonNode event = outboxEvent(claimId);
        assertThat(event.get("eventType").asText()).isEqualTo("claim.denied");
        String failingRule = switch (reason) {
            case "POLICY_NOT_FOUND" -> "POLICY_EXISTS";
            case "POLICY_LAPSED" -> "POLICY_ACTIVE";
            case "OVER_LIMIT" -> "WITHIN_COVERAGE";
            case "BELOW_DEDUCTIBLE" -> "ABOVE_DEDUCTIBLE";
            default -> throw new IllegalArgumentException("Unexpected test reason: " + reason);
        };
        JsonNode ruleTrace = event.at("/payload/ruleTrace");
        assertThat(ruleTrace.get(ruleTrace.size() - 1).asText()).isEqualTo(failingRule);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox WHERE aggregate_id = ?",
                Integer.class,
                claimId)).isEqualTo(1);
    }

    private void sendClaim(UUID claimId, UUID eventId, String policyNumber, long amountCents, String correlation)
            throws Exception {
        sendRaw(claimEvent(claimId, eventId, policyNumber, amountCents, correlation), claimId);
    }

    private void sendRaw(String raw, UUID claimId) throws Exception {
        kafkaTemplate.send("claim.received", claimId.toString(), raw).get(10, TimeUnit.SECONDS);
    }

    private String claimEvent(UUID claimId, UUID eventId, String policyNumber, long amountCents, String correlation)
            throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("policyNumber", policyNumber);
        payload.put("claimantName", "Synthetic Claimant");
        payload.put("incidentDate", "2026-12-20");
        payload.put("claimedAmountCents", amountCents);
        payload.put("description", "Synthetic collision");
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId.toString());
        envelope.put("eventType", "claim.received");
        envelope.put("eventVersion", 1);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("claimId", claimId.toString());
        envelope.put("correlationId", correlation);
        envelope.put("payload", payload);
        return objectMapper.writeValueAsString(envelope);
    }

    private void awaitDecision(UUID claimId) {
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM decisions WHERE claim_id = ?",
                        Integer.class,
                        claimId)).isEqualTo(1));
    }

    private void awaitInboxCount(UUID eventId, int expectedCount) {
        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM inbox WHERE consumer_name = 'claim-adjudication' AND event_id = ?",
                        Integer.class,
                        eventId)).isEqualTo(expectedCount));
    }

    private String decisionOutcome(UUID claimId) {
        return jdbcTemplate.queryForObject(
                "SELECT outcome FROM decisions WHERE claim_id = ?",
                String.class,
                claimId);
    }

    private String decisionReason(UUID claimId) {
        return jdbcTemplate.queryForObject(
                "SELECT reason_code FROM decisions WHERE claim_id = ?",
                String.class,
                claimId);
    }

    private JsonNode outboxEvent(UUID claimId) throws Exception {
        String payload = jdbcTemplate.queryForObject(
                "SELECT payload::text FROM outbox WHERE aggregate_id = ?",
                String.class,
                claimId);
        return objectMapper.readTree(payload);
    }

    private void assertDltContains(String eventId) throws Exception {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(java.util.List.of("claim.received.dlt"));
            Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                var records = consumer.poll(Duration.ofMillis(500));
                boolean found = false;
                for (var record : records) {
                    JsonNode body = objectMapper.readTree(record.value());
                    String originalEnvelope = body.has("originalEnvelope")
                            ? body.path("originalEnvelope").toString()
                            : body.path("originalPayload").asText();
                    if (originalEnvelope.contains(eventId)) {
                        assertThat(body.path("errorClass").asText()).isNotBlank();
                        assertThat(body.path("attempts").asInt()).isEqualTo(1);
                        assertThat(body.path("failureType").asText()).isEqualTo("POISON");
                        found = true;
                    }
                }
                assertThat(found).isTrue();
            });
        }
    }

    @TestConfiguration
    static class TransientFailureConfiguration {
        @Bean
        @Primary
        ClaimReceivedProcessor failOnceForMarkedEvent(AdjudicationService delegate) {
            return new ClaimReceivedProcessor() {
                private boolean failed;
                private int postCommitFailures;

                @Override
                public void process(String message) {
                    if (!failed && message.contains("retry-once")) {
                        failed = true;
                        throw new TransientProcessingException("test transient failure");
                    }
                    delegate.process(message);
                    if (message.contains("retry-after-commit") && postCommitFailures < 5) {
                        postCommitFailures++;
                        throw new TransientProcessingException("test failure after committed processing");
                    }
                }
            };
        }
    }
}
