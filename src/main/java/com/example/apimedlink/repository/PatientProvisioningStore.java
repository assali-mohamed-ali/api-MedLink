package com.example.apimedlink.repository;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PatientProvisioningStore {

    public record Operation(UUID id, String addressKey, UUID userId, String state, int attempts) {}

    private final JdbcClient db;

    public PatientProvisioningStore(JdbcClient db) {
        this.db = db;
    }

    public boolean begin(UUID id, String addressKey) {
        return db.sql("""
                INSERT INTO patient_provisioning_operations (id, address_key, state, next_attempt_at)
                VALUES (:id, :address, 'CREATING', now() + interval '2 minutes')
                ON CONFLICT (address_key) WHERE state IN ('CREATING', 'FINALIZING', 'CLEANING') DO NOTHING
                """).param("id", id).param("address", addressKey).update() == 1;
    }

    public Optional<Operation> lock(UUID id) {
        return db.sql("""
                SELECT id, address_key, user_id, state, attempts FROM patient_provisioning_operations
                WHERE id = :id AND state IN ('CREATING', 'FINALIZING', 'CLEANING') FOR UPDATE
                """).param("id", id).query(Operation.class).optional();
    }

    public Optional<Operation> lockDue(Instant now) {
        return db.sql("""
                SELECT id, address_key, user_id, state, attempts FROM patient_provisioning_operations
                WHERE state IN ('CREATING', 'FINALIZING', 'CLEANING') AND next_attempt_at <= :now
                ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED
                """).param("now", now.atOffset(ZoneOffset.UTC)).query(Operation.class).optional();
    }

    public void transition(UUID operation, UUID user, String nextState) {
        db.sql("""
                UPDATE patient_provisioning_operations SET user_id = :user, state = :state,
                    next_attempt_at = now(), attempts = 0 WHERE id = :id
                """).param("id", operation).param("user", user).param("state", nextState).update();
    }

    public void retry(UUID operation, int attempts, Instant when, String outcome) {
        db.sql("""
                UPDATE patient_provisioning_operations SET attempts = :attempts, next_attempt_at = :due,
                    outcome = :outcome WHERE id = :id
                """).param("id", operation).param("attempts", attempts)
                .param("due", when.atOffset(ZoneOffset.UTC)).param("outcome", outcome).update();
    }

    public void finish(UUID operation, String state, String outcome) {
        db.sql("""
                UPDATE patient_provisioning_operations SET state = :state, outcome = :outcome,
                    finished_at = now() WHERE id = :id
                """).param("id", operation).param("state", state).param("outcome", outcome).update();
    }
}
