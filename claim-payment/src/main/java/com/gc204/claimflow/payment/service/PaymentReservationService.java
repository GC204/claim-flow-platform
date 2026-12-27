package com.gc204.claimflow.payment.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.gc204.claimflow.payment.model.ApprovedPayment;
import com.gc204.claimflow.payment.model.PaymentRecord;
import com.gc204.claimflow.payment.repository.PaymentRepository;

@Service
public class PaymentReservationService {
    private final JdbcTemplate jdbcTemplate;
    private final PaymentRepository paymentRepository;

    public PaymentReservationService(JdbcTemplate jdbcTemplate, PaymentRepository paymentRepository) {
        this.jdbcTemplate = jdbcTemplate;
        this.paymentRepository = paymentRepository;
    }

    @Transactional
    public PaymentRecord reserve(ApprovedPayment approval) {
        UUID paymentId = UUID.randomUUID();
        Instant createdAt = Instant.now();
        jdbcTemplate.update(
                """
                INSERT INTO payments (
                    id, claim_id, source_event_id, correlation_id, amount_cents,
                    status, ledger_ref, created_at
                ) VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?)
                ON CONFLICT (claim_id) DO NOTHING
                """,
                paymentId,
                approval.claimId(),
                approval.eventId(),
                approval.correlationId(),
                approval.amountCents(),
                "pay-" + approval.claimId(),
                Timestamp.from(createdAt));
        return paymentRepository.findByClaimId(approval.claimId());
    }

    public PaymentRecord findById(UUID paymentId) {
        return paymentRepository.findById(paymentId);
    }
}
