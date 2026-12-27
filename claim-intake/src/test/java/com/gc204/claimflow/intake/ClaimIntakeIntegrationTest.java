package com.gc204.claimflow.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.redis.testcontainers.RedisContainer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import com.gc204.claimflow.intake.kafka.OutboxRelay;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ClaimIntakeIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("intake")
            .withUsername("claimflow")
            .withPassword("claimflow");

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.2");

    @Container
    @ServiceConnection
    static final RedisContainer REDIS = new RedisContainer("redis:7-alpine");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OutboxRelay outboxRelay;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @BeforeEach
    void clearData() {
        jdbcTemplate.update("TRUNCATE TABLE outbox, claim_view, claims");
    }

    @Test
    void sameKeyReturnsOneClaimAndOneOutboxRow() throws Exception {
        String body = claimBody(5000);

        MvcResult first = mockMvc.perform(post("/claims")
                        .header("Idempotency-Key", "key-same")
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        MvcResult replay = mockMvc.perform(post("/claims")
                        .header("Idempotency-Key", "key-same")
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode firstJson = objectMapper.readTree(first.getResponse().getContentAsString());
        JsonNode replayJson = objectMapper.readTree(replay.getResponse().getContentAsString());
        assertThat(replayJson.get("id").asText()).isEqualTo(firstJson.get("id").asText());
        assertThat(count("claims")).isEqualTo(1);
        assertThat(count("claim_view")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentBodyReturnsConflict() throws Exception {
        mockMvc.perform(post("/claims")
                        .header("Idempotency-Key", "key-conflict")
                        .contentType("application/json")
                        .content(claimBody(5000)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/claims")
                        .header("Idempotency-Key", "key-conflict")
                        .contentType("application/json")
                        .content(claimBody(6000)))
                .andExpect(status().isConflict());

        assertThat(count("claims")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);
    }

    @Test
    void concurrentSameKeyCreatesOneClaimAndBothGetIt() throws Exception {
        int requests = 8;
        ExecutorService executor = Executors.newFixedThreadPool(requests);
        CountDownLatch ready = new CountDownLatch(requests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();

        for (int i = 0; i < requests; i++) {
            futures.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                MvcResult result = mockMvc.perform(post("/claims")
                                .header("Idempotency-Key", "key-concurrent")
                                .contentType("application/json")
                                .content(claimBody(5000)))
                        .andReturn();
                assertThat(result.getResponse().getStatus()).isIn(201, 200);
                return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
            }));
        }

        ready.await();
        start.countDown();
        List<String> ids = futures.stream().map(future -> {
            try {
                return future.get();
            } catch (Exception exception) {
                throw new RuntimeException(exception);
            }
        }).distinct().toList();

        executor.shutdownNow();
        assertThat(ids).hasSize(1);
        assertThat(count("claims")).isEqualTo(1);
        assertThat(count("claim_view")).isEqualTo(1);
        assertThat(count("outbox")).isEqualTo(1);

        mockMvc.perform(get("/claims/" + ids.get(0)))
                .andExpect(status().isOk());
    }

    @Test
    void relayMarksOneOutboxRowPublishedAndCanRepublish() throws Exception {
        mockMvc.perform(post("/claims")
                        .header("Idempotency-Key", "key-relay")
                        .contentType("application/json")
                        .content(claimBody(5000)))
                .andExpect(status().isCreated());

        outboxRelay.relayPending();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox WHERE published_at IS NOT NULL",
                Integer.class)).isEqualTo(1);

        jdbcTemplate.update("UPDATE outbox SET published_at = NULL");
        outboxRelay.relayPending();

        assertThat(count("outbox")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox WHERE published_at IS NOT NULL",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void claimListIsNewestFirst() throws Exception {
        UUID olderId = submitClaim("key-list-older");
        UUID newerId = submitClaim("key-list-newer");
        jdbcTemplate.update(
                "UPDATE claim_view SET received_at = ? WHERE claim_id = ?",
                java.sql.Timestamp.from(Instant.parse("2026-12-24T10:00:00Z")),
                olderId);
        jdbcTemplate.update(
                "UPDATE claim_view SET received_at = ? WHERE claim_id = ?",
                java.sql.Timestamp.from(Instant.parse("2026-12-24T11:00:00Z")),
                newerId);

        mockMvc.perform(get("/claims"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$[0].claimId").value(newerId.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$[1].claimId").value(olderId.toString()));
    }

    @Test
    void timelineUsesRedisAndLoadsFromClaimViewAfterCacheMiss() throws Exception {
        UUID claimId = submitClaim("key-timeline");
        UUID paymentId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                UPDATE claim_view
                SET decision_outcome = 'APPROVED', rule_trace = '["POLICY_EXISTS","POLICY_ACTIVE"]'::jsonb,
                    payable_amount_cents = 4000, decided_at = now(), payment_id = ?,
                    payment_status = 'COMPLETED', ledger_ref = ?, paid_at = now()
                WHERE claim_id = ?
                """,
                paymentId,
                "pay-" + claimId,
                claimId);

        mockMvc.perform(get("/claims/{id}/timeline", claimId))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.claim.claimId").value(claimId.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.receivedAt").isNotEmpty())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.decision.outcome").value("APPROVED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.decision.ruleTrace[0]").value("POLICY_EXISTS"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.payment.paymentId").value(paymentId.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.payment.ledgerRef").value("pay-" + claimId))
                .andReturn();

        String cacheKey = "claimflow:timeline:" + claimId;
        assertThat(redisTemplate.opsForValue().get(cacheKey)).isNotNull();
        jdbcTemplate.update(
                """
                UPDATE claim_view
                SET decision_outcome = 'DENIED', reason_code = 'POLICY_LAPSED',
                    rule_trace = '["POLICY_EXISTS","POLICY_ACTIVE"]'::jsonb,
                    payable_amount_cents = NULL, payment_id = NULL, payment_status = NULL,
                    ledger_ref = NULL, paid_at = NULL
                WHERE claim_id = ?
                """,
                claimId);

        mockMvc.perform(get("/claims/{id}/timeline", claimId))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.decision.outcome").value("APPROVED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.payment.status").value("COMPLETED"));

        redisTemplate.delete(cacheKey);
        mockMvc.perform(get("/claims/{id}/timeline", claimId))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.decision.outcome").value("DENIED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.decision.reasonCode").value("POLICY_LAPSED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.payment").doesNotExist());
        assertThat(redisTemplate.opsForValue().get(cacheKey)).isNotNull();
    }

    @Test
    void pendingTimelineIsNotCachedBeforeAProjectionArrives() throws Exception {
        UUID claimId = submitClaim("key-timeline-pending");
        String cacheKey = "claimflow:timeline:" + claimId;

        mockMvc.perform(get("/claims/{id}/timeline", claimId))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.decision").doesNotExist());
        assertThat(redisTemplate.opsForValue().get(cacheKey)).isNull();

        jdbcTemplate.update(
                """
                UPDATE claim_view
                SET decision_outcome = 'DENIED', reason_code = 'POLICY_LAPSED',
                    rule_trace = '["POLICY_EXISTS","POLICY_ACTIVE"]'::jsonb, decided_at = now()
                WHERE claim_id = ?
                """,
                claimId);

        mockMvc.perform(get("/claims/{id}/timeline", claimId))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.decision.outcome").value("DENIED"));
        assertThat(redisTemplate.opsForValue().get(cacheKey)).isNotNull();
    }

    private UUID submitClaim(String idempotencyKey) throws Exception {
        MvcResult result = mockMvc.perform(post("/claims")
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType("application/json")
                        .content(claimBody(5000)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .get("id").asText());
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private String claimBody(long amountCents) {
        return """
                {
                  "policyNumber": "POL-100",
                  "claimantName": "Synthetic Claimant",
                  "incidentDate": "2026-12-20",
                  "claimedAmountCents": %d,
                  "description": "Synthetic collision"
                }
                """.formatted(amountCents);
    }
}
