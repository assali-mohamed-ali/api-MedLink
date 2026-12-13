package com.example.apimedlink.service;

import com.example.apimedlink.model.EmailToken.Purpose;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailPreparationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Durable delivery of account links. Relay acceptance is recorded and may be observed more than once. */
@Service
public class VerificationEmailOutbox {
    private static final Logger log = LoggerFactory.getLogger(VerificationEmailOutbox.class);
    private static final int IV_BYTES = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate db;
    private final MailService mail;
    private final EmailTokenService tokens;
    private final JsonMapper json;
    private final MeterRegistry metrics;
    private final TransactionTemplate worker;
    private final SecretKeySpec key;

    public VerificationEmailOutbox(JdbcTemplate db, MailService mail, EmailTokenService tokens, JsonMapper json,
            MeterRegistry metrics, TransactionTemplate transactions,
            @Value("${app.mfa.encryption-key}") String masterKey) {
        this.db = db;
        this.mail = mail;
        this.tokens = tokens;
        this.json = json;
        this.metrics = metrics;
        this.worker = transactions;
        Gauge.builder("medlink.mail.outbox.pending", this,
                outbox -> outbox.pendingCount()).register(metrics);
        Gauge.builder("medlink.mail.outbox.oldest.pending.seconds", this,
                outbox -> outbox.oldestPendingSeconds()).register(metrics);
        try {
            Mac derivation = Mac.getInstance("HmacSHA256");
            derivation.init(new SecretKeySpec(Base64.getDecoder().decode(masterKey.trim()), "HmacSHA256"));
            this.key = new SecretKeySpec(derivation.doFinal(
                    "medlink-verification-email-outbox-v1".getBytes(StandardCharsets.US_ASCII)), "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot initialize verification delivery encryption", e);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(UUID user, Purpose purpose, String address, String firstName, String token) {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        db.update("""
                INSERT INTO verification_email_outbox (id, user_id, sealed_payload, next_attempt_at, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, user, seal(id, new Message(address, firstName, token, purpose)), utc(now),
                utc(now.plus(purpose.validity())));
    }

    @Scheduled(initialDelayString = "${app.mail.verification-outbox-interval-ms:1000}",
            fixedDelayString = "${app.mail.verification-outbox-interval-ms:1000}")
    void runDue() {
        runDue(Instant.now());
    }

    private double pendingCount() {
        return db.queryForObject("""
                SELECT count(*) FROM verification_email_outbox WHERE status = 'PENDING'
                """, Long.class);
    }

    private double oldestPendingSeconds() {
        return db.queryForObject("""
                SELECT coalesce(extract(epoch FROM (now() - min(created_at))), 0)
                FROM verification_email_outbox WHERE status = 'PENDING'
                """, Double.class);
    }

    public void runDue(Instant now) {
        for (int i = 0; i < 10; i++) {
            if (!Boolean.TRUE.equals(worker.execute(status -> deliver(select(now), now)))) {
                break;
            }
        }
        db.update("DELETE FROM verification_email_outbox WHERE finished_at < ?", utc(now.minusSeconds(604800)));
    }

    private List<Delivery> select(Instant now) {
        String due = """
                SELECT id, user_id, sealed_payload, expires_at, attempts FROM verification_email_outbox
                WHERE status = 'PENDING' AND next_attempt_at <= ?
                """;
        String claim = " ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED";
        var mapper = (org.springframework.jdbc.core.RowMapper<Delivery>) (row, n) -> new Delivery(
                row.getObject("id", UUID.class), row.getObject("user_id", UUID.class),
                row.getBytes("sealed_payload"), row.getObject("expires_at", OffsetDateTime.class).toInstant(),
                row.getInt("attempts"));
        return db.query(due + claim, mapper, utc(now));
    }

    private boolean deliver(List<Delivery> selected, Instant now) {
        if (selected.isEmpty()) {
            return false;
        }
        Delivery delivery = selected.get(0);
        if (!delivery.expires().isAfter(now)) {
            finish(delivery.id(), "EXPIRED", now);
            return true;
        }
        Message message;
        try {
            message = open(delivery.id(), delivery.payload());
        } catch (RuntimeException unreadable) {
            finish(delivery.id(), "FAILED", now);
            return true;
        }
        // V38 payloads have no purpose and contain only verification links.
        Purpose purpose = message.purpose() == null ? Purpose.VERIFY_EMAIL : message.purpose();
        if (!tokens.isValid(message.token(), purpose, delivery.user(), now)
                || !addressIsCurrent(delivery.user(), message.address())) {
            finish(delivery.id(), "EXPIRED", now);
            return true;
        }
        try {
            String messageId = "<verification-" + delivery.id() + "@medlink>";
            switch (purpose) {
                case VERIFY_EMAIL -> mail.sendEmailVerification(
                        message.address(), message.firstName(), message.token(), messageId);
                case ACTIVATE_ACCOUNT -> mail.sendAccountActivation(
                        message.address(), message.firstName(), message.token(), messageId);
                case MFA_ENROLMENT -> mail.sendMfaEnrolmentLink(
                        message.address(), message.firstName(), message.token(), messageId);
                case PASSWORD_RESET -> mail.sendPasswordReset(
                        message.address(), message.firstName(), message.token(), messageId);
            }
            finish(delivery.id(), "ACCEPTED", now);
        } catch (MailAuthenticationException | MailPreparationException permanent) {
            finish(delivery.id(), "FAILED", now);
        } catch (MailException temporary) {
            int attempts = delivery.attempts() + 1;
            if (attempts >= 8) {
                finish(delivery.id(), "FAILED", now);
            } else {
                metrics.counter("medlink.mail.outbox.retry", "purpose", purpose.name()).increment();
                db.update("UPDATE verification_email_outbox SET attempts = ?, next_attempt_at = ? WHERE id = ?",
                        attempts, utc(now.plusSeconds(Math.min(3600, 30L << attempts))), delivery.id());
            }
        }
        return true;
    }

    private boolean addressIsCurrent(UUID user, String address) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM users WHERE id = ? AND lower(email) = lower(?))
                """, Boolean.class, user, address));
    }

    private void finish(UUID id, String status, Instant now) {
        db.update("""
                UPDATE verification_email_outbox SET status = ?, sealed_payload = NULL, finished_at = ? WHERE id = ?
                """, status, utc(now), id);
        metrics.counter("medlink.mail.verification.outbox", "outcome", status).increment();
        if ("FAILED".equals(status)) {
            log.warn("Account email delivery reached a terminal failure");
        }
    }

    private byte[] seal(UUID id, Message message) {
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        try {
            byte[] ciphertext = cipher(id, iv, Cipher.ENCRYPT_MODE).doFinal(json.writeValueAsBytes(message));
            return ByteBuffer.allocate(iv.length + ciphertext.length).put(iv).put(ciphertext).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot seal verification delivery", e);
        }
    }

    private Message open(UUID id, byte[] payload) {
        try {
            var iv = java.util.Arrays.copyOf(payload, IV_BYTES);
            byte[] clear = cipher(id, iv, Cipher.DECRYPT_MODE).doFinal(payload, IV_BYTES, payload.length - IV_BYTES);
            return json.readValue(clear, Message.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot open verification delivery", e);
        }
    }

    private Cipher cipher(UUID id, byte[] iv, int mode) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, iv));
        cipher.updateAAD(id.toString().getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private record Message(String address, String firstName, String token, Purpose purpose) { }

    private record Delivery(UUID id, UUID user, byte[] payload, Instant expires, int attempts) { }
}
