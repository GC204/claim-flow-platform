package com.gc204.claimflow.payment.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.gc204.claimflow.payment.model.LedgerEntry;
import com.gc204.claimflow.payment.model.LedgerPort;
import com.gc204.claimflow.payment.model.PaymentRecord;

@Service
public class SyntheticLedgerService implements LedgerPort {
    private final JdbcTemplate jdbcTemplate;

    public SyntheticLedgerService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional
    public LedgerEntry post(PaymentRecord payment) {
        Instant now = Instant.now();
        jdbcTemplate.update(
                """
                INSERT INTO ledger_entries (id, reference, payment_id, amount_cents, posted_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (reference) DO NOTHING
                """,
                UUID.randomUUID(),
                payment.ledgerRef(),
                payment.id(),
                payment.amountCents(),
                Timestamp.from(now));
        LedgerEntry entry = jdbcTemplate.queryForObject(
                """
                SELECT id, reference, payment_id, amount_cents, posted_at
                FROM ledger_entries WHERE reference = ?
                """,
                (rs, rowNum) -> new LedgerEntry(
                        rs.getObject("id", UUID.class),
                        rs.getString("reference"),
                        rs.getObject("payment_id", UUID.class),
                        rs.getLong("amount_cents"),
                        rs.getTimestamp("posted_at").toInstant()),
                payment.ledgerRef());
        if (!entry.paymentId().equals(payment.id())
                || entry.amountCents() != payment.amountCents()) {
            throw new IllegalStateException("Ledger reference is already used by a different payment");
        }
        return entry;
    }
}
