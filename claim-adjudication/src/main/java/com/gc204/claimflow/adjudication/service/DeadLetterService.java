package com.gc204.claimflow.adjudication.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.gc204.claimflow.adjudication.api.DeadLetterRecord;
import com.gc204.claimflow.adjudication.api.DeadLetterSummary;
import com.gc204.claimflow.adjudication.exception.DeadLetterNotFoundException;
import com.gc204.claimflow.adjudication.exception.PoisonMessageException;

@Service
public class DeadLetterService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public DeadLetterService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public UUID record(ConsumerRecord<?, ?> record, Throwable failure, String failureType, int attempts) {
        String payload = String.valueOf(record.value());
        UUID eventId = eventId(payload);
        String errorClass = rootFailure(failure).getClass().getName();
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO dead_letters (
                    id, original_topic, event_id, partition_key, payload, payload_hash,
                    error_class, failure_type, attempts, created_at
                ) VALUES (?, ?, ?::uuid, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (original_topic, payload_hash) DO UPDATE
                SET attempts = GREATEST(dead_letters.attempts, EXCLUDED.attempts),
                    error_class = EXCLUDED.error_class,
                    failure_type = EXCLUDED.failure_type,
                    created_at = EXCLUDED.created_at,
                    replayed_at = NULL
                RETURNING id
                """,
                UUID.class,
                UUID.randomUUID(),
                record.topic(),
                eventId == null ? null : eventId.toString(),
                record.key() == null ? null : record.key().toString(),
                payload,
                hash(payload),
                errorClass,
                failureType,
                Math.max(1, attempts),
                Timestamp.from(Instant.now()));
    }

    public DeadLetterSummary list() {
        long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dead_letters WHERE replayed_at IS NULL",
                Long.class);
        List<DeadLetterRecord> records = jdbcTemplate.query(
                """
                SELECT id, original_topic, event_id, payload, error_class, failure_type,
                       attempts, created_at, replayed_at
                FROM dead_letters
                WHERE replayed_at IS NULL
                ORDER BY created_at, id
                """,
                (rs, rowNum) -> new DeadLetterRecord(
                        rs.getObject("id", UUID.class),
                        rs.getString("original_topic"),
                        rs.getObject("event_id", UUID.class),
                        rs.getString("payload"),
                        rs.getString("error_class"),
                        rs.getString("failure_type"),
                        rs.getInt("attempts"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("replayed_at") == null
                                ? null
                                : rs.getTimestamp("replayed_at").toInstant()));
        return new DeadLetterSummary(count, records);
    }

    public DeadLetterRecord find(UUID id) {
        try {
            return jdbcTemplate.queryForObject(
                    """
                    SELECT id, original_topic, event_id, payload, error_class, failure_type,
                           attempts, created_at, replayed_at
                    FROM dead_letters WHERE id = ?
                    """,
                    (rs, rowNum) -> new DeadLetterRecord(
                            rs.getObject("id", UUID.class),
                            rs.getString("original_topic"),
                            rs.getObject("event_id", UUID.class),
                            rs.getString("payload"),
                            rs.getString("error_class"),
                            rs.getString("failure_type"),
                            rs.getInt("attempts"),
                            rs.getTimestamp("created_at").toInstant(),
                            rs.getTimestamp("replayed_at") == null
                                    ? null
                                    : rs.getTimestamp("replayed_at").toInstant()),
                    id);
        } catch (EmptyResultDataAccessException exception) {
            throw new DeadLetterNotFoundException(id);
        }
    }

    @Transactional
    public UUID markReplayed(UUID id) {
        int updated = jdbcTemplate.update(
                "UPDATE dead_letters SET replayed_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()),
                id);
        if (updated != 1) {
            throw new DeadLetterNotFoundException(id);
        }
        return id;
    }

    public String partitionKey(UUID id) {
        return jdbcTemplate.queryForObject(
                "SELECT partition_key FROM dead_letters WHERE id = ?",
                String.class,
                id);
    }

    public UUID record(ConsumerRecord<?, ?> record, Throwable failure, int attempts) {
        return record(record, failure, "TRANSIENT", attempts);
    }

    public static boolean isPoison(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof PoisonMessageException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private Throwable rootFailure(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    private UUID eventId(String payload) {
        try {
            JsonNode node = objectMapper.readTree(payload);
            JsonNode value = node == null ? null : node.get("eventId");
            return value != null && value.isTextual() ? UUID.fromString(value.asText()) : null;
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            return null;
        }
    }

    private String hash(String payload) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public String dltPayload(ConsumerRecord<?, ?> record, Throwable failure, String failureType, int attempts) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("originalTopic", record.topic());
        String originalPayload = String.valueOf(record.value());
        try {
            JsonNode originalEnvelope = objectMapper.readTree(originalPayload);
            if (originalEnvelope == null) {
                metadata.put("originalPayload", originalPayload);
            } else {
                metadata.put("originalEnvelope", originalEnvelope);
            }
        } catch (JsonProcessingException exception) {
            metadata.put("originalPayload", originalPayload);
        }
        metadata.put("errorClass", rootFailure(failure).getClass().getName());
        metadata.put("failureType", failureType);
        metadata.put("attempts", attempts);
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize DLT metadata", exception);
        }
    }
}
