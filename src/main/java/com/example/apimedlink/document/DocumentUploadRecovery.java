package com.example.apimedlink.document;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Records a generated object key before any PUT and serializes cleanup with metadata creation. */
@Component
public class DocumentUploadRecovery {
    private static final Logger log = LoggerFactory.getLogger(DocumentUploadRecovery.class);
    private static final long GRACE_SECONDS = 3600;

    private final JdbcTemplate db;
    private final DocumentStorage storage;
    private final TransactionTemplate tx;

    public DocumentUploadRecovery(JdbcTemplate db, DocumentStorage storage, TransactionTemplate transactions) {
        this.db = db;
        this.storage = storage;
        this.tx = new TransactionTemplate(transactions.getTransactionManager());
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public <T> T complete(String key, Supplier<T> upload) {
        tx.executeWithoutResult(status -> db.update("""
                INSERT INTO document_upload_recovery (storage_key, next_attempt_at) VALUES (?, ?)
                """, key, utc(Instant.now().plusSeconds(GRACE_SECONDS))));
        try {
            return tx.execute(status -> {
                // Acquire the same lock as the worker before starting external I/O.
                db.queryForObject("""
                        SELECT storage_key FROM document_upload_recovery WHERE storage_key = ? FOR UPDATE
                        """, String.class, key);
                T saved = upload.get();
                finish(key);
                return saved;
            });
        } catch (RuntimeException failure) {
            try {
                tx.executeWithoutResult(status -> {
                    var locked = db.query("""
                            SELECT storage_key FROM document_upload_recovery WHERE storage_key = ? FOR UPDATE
                            """, (row, n) -> row.getString(1), key);
                    if (!locked.isEmpty() && !referenced(key)) {
                        storage.delete(key);
                        // A timed-out PUT can still finish at the object store. Keep the delayed check.
                    }
                });
            } catch (RuntimeException cleanupFailed) {
                log.warn("Immediate document cleanup deferred to the recovery worker");
            }
            throw failure;
        }
    }

    @Scheduled(fixedDelayString = "${app.documents.cleanup-interval-ms:60000}")
    void runDue() {
        runDue(Instant.now());
    }

    void runDue(Instant now) {
        for (int i = 0; i < 10; i++) {
            if (!Boolean.TRUE.equals(tx.execute(status -> recoverOne(now)))) {
                return;
            }
        }
    }

    private boolean recoverOne(Instant now) {
        var due = db.query("""
                SELECT storage_key, attempts FROM document_upload_recovery
                WHERE next_attempt_at <= ? ORDER BY next_attempt_at
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Pending(row.getString(1), row.getInt(2)), utc(now));
        if (due.isEmpty()) {
            return false;
        }
        Pending item = due.get(0);
        if (!referenced(item.key())) {
            try {
                storage.delete(item.key());
            } catch (RuntimeException unavailable) {
                int attempts = Math.min(16, item.attempts() + 1);
                long delay = Math.min(3600, 30L << attempts);
                db.update("UPDATE document_upload_recovery SET attempts = ?, next_attempt_at = ? WHERE storage_key = ?",
                        attempts, utc(now.plusSeconds(delay)), item.key());
                if (attempts >= 5) {
                    log.warn("Document cleanup is still failing after repeated storage retries");
                }
                return true;
            }
        }
        finish(item.key());
        return true;
    }

    private boolean referenced(String key) {
        return Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM patient_documents WHERE storage_key = ?)", Boolean.class, key));
    }

    private void finish(String key) {
        db.update("DELETE FROM document_upload_recovery WHERE storage_key = ?", key);
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private record Pending(String key, int attempts) { }
}
