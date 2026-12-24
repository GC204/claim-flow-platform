package com.gc204.claimflow.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OutboxRelay outboxRelay;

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
