package com.gc204.claimflow.payment.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import com.gc204.claimflow.payment.model.PaymentRecord;

@Repository
public class PaymentRepository {
    private final JdbcTemplate jdbcTemplate;

    public PaymentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public PaymentRecord findByClaimId(UUID claimId) {
        return jdbcTemplate.queryForObject(
                """
                SELECT id, claim_id, source_event_id, correlation_id, amount_cents,
                       status, ledger_ref, created_at
                FROM payments WHERE claim_id = ?
                """,
                (rs, rowNum) -> new PaymentRecord(
                        rs.getObject("id", UUID.class),
                        rs.getObject("claim_id", UUID.class),
                        rs.getObject("source_event_id", UUID.class),
                        rs.getString("correlation_id"),
                        rs.getLong("amount_cents"),
                        rs.getString("status"),
                        rs.getString("ledger_ref"),
                        rs.getTimestamp("created_at").toInstant()),
                claimId);
    }

    public PaymentRecord findById(UUID paymentId) {
        return jdbcTemplate.queryForObject(
                """
                SELECT id, claim_id, source_event_id, correlation_id, amount_cents,
                       status, ledger_ref, created_at
                FROM payments WHERE id = ?
                """,
                (rs, rowNum) -> new PaymentRecord(
                        rs.getObject("id", UUID.class),
                        rs.getObject("claim_id", UUID.class),
                        rs.getObject("source_event_id", UUID.class),
                        rs.getString("correlation_id"),
                        rs.getLong("amount_cents"),
                        rs.getString("status"),
                        rs.getString("ledger_ref"),
                        rs.getTimestamp("created_at").toInstant()),
                paymentId);
    }

    public List<PaymentRecord> findStalePending(Instant cutoff) {
        return jdbcTemplate.query(
                """
                SELECT id, claim_id, source_event_id, correlation_id, amount_cents,
                       status, ledger_ref, created_at
                FROM payments
                WHERE status = 'PENDING' AND created_at <= ?
                ORDER BY created_at, id
                """,
                (rs, rowNum) -> new PaymentRecord(
                        rs.getObject("id", UUID.class),
                        rs.getObject("claim_id", UUID.class),
                        rs.getObject("source_event_id", UUID.class),
                        rs.getString("correlation_id"),
                        rs.getLong("amount_cents"),
                        rs.getString("status"),
                        rs.getString("ledger_ref"),
                        rs.getTimestamp("created_at").toInstant()),
                Timestamp.from(cutoff));
    }

}
