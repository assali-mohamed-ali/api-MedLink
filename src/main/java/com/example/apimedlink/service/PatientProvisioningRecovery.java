package com.example.apimedlink.service;

import com.example.apimedlink.exception.KeycloakUnavailableException;
import com.example.apimedlink.model.EmailToken.Purpose;
import com.example.apimedlink.repository.PatientProvisioningStore;
import com.example.apimedlink.repository.PatientProvisioningStore.Operation;
import com.example.apimedlink.repository.PatientRepository;
import com.example.apimedlink.repository.UserRepository;
import jakarta.persistence.EntityNotFoundException;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PatientProvisioningRecovery {

    private static final Logger log = LoggerFactory.getLogger(PatientProvisioningRecovery.class);

    private final PatientProvisioningStore operations;
    private final UserRepository users;
    private final PatientRepository patients;
    private final KeycloakAdminService keycloak;
    private final EmailTokenService tokens;
    private final VerificationEmailOutbox mail;
    private final TransactionTemplate tx;

    public PatientProvisioningRecovery(PatientProvisioningStore operations, UserRepository users,
            PatientRepository patients, KeycloakAdminService keycloak, EmailTokenService tokens,
            VerificationEmailOutbox mail, TransactionTemplate tx) {
        this.operations = operations;
        this.users = users;
        this.patients = patients;
        this.keycloak = keycloak;
        this.tokens = tokens;
        this.mail = mail;
        this.tx = tx;
    }

    static String marker(UUID operation) {
        return "medlink-registration-" + operation;
    }

    void reconcile(UUID id) {
        try {
            if (Boolean.TRUE.equals(tx.execute(status -> runById(id)))) {
                // Checkpoint ownership before DELETE, so a crash after DELETE can be reconciled.
                tx.executeWithoutResult(status -> runById(id));
            }
        } catch (RuntimeException failure) {
            log.warn("Patient provisioning operation {} deferred ({})", id, failure.getClass().getSimpleName());
        }
    }

    private boolean runById(UUID id) {
        return operations.lock(id).map(operation -> run(operation, Instant.now())).orElse(false);
    }

    @Scheduled(initialDelayString = "${app.patient-provisioning.poll-interval:15s}",
            fixedDelayString = "${app.patient-provisioning.poll-interval:15s}")
    void poll() {
        runDue(Instant.now());
    }

    public void runDue(Instant now) {
        for (int i = 0; i < 10; i++) {
            if (!Boolean.TRUE.equals(tx.execute(status -> operations.lockDue(now).map(operation -> {
                run(operation, now);
                return true;
            }).orElse(false)))) {
                return;
            }
        }
    }

    private boolean run(Operation operation, Instant now) {
        try {
            if ("FINALIZING".equals(operation.state())) {
                finalizeProfile(operation);
            } else {
                return cleanUp(operation, now);
            }
        } catch (KeycloakUnavailableException | EntityNotFoundException unavailable) {
            retry(operation, now, "IDENTITY_UNAVAILABLE");
        }
        return false;
    }

    private void finalizeProfile(Operation operation) {
        var profile = patients.findById(operation.userId()).orElse(null);
        if (profile == null || !operation.addressKey().equals(EmailTokenService.hash(profile.getEmail()))) {
            terminal(operation, "PROFILE_MISMATCH");
            return;
        }
        keycloak.finishPatientProvisioning(operation.userId(), marker(operation.id()), profile.getEmail());
        String token = tokens.issue(operation.userId(), Purpose.VERIFY_EMAIL);
        mail.enqueue(operation.userId(), Purpose.VERIFY_EMAIL, profile.getEmail(), profile.getFirstName(), token);
        operations.finish(operation.id(), "COMPLETE", "VERIFICATION_QUEUED");
    }

    private boolean cleanUp(Operation operation, Instant now) {
        var pending = keycloak.findUserByUsername(marker(operation.id()));
        if (pending.isEmpty()) {
            if (operation.userId() != null) {
                // A missing marker may also mean the identity was renamed by an operator.
                try {
                    keycloak.getUser(operation.userId());
                    terminal(operation, "OWNERSHIP_UNPROVEN");
                } catch (EntityNotFoundException gone) {
                    operations.finish(operation.id(), "CLEANED", "OWNED_IDENTITY_REMOVED");
                }
            } else {
                // A missing row after a timeout does not prove the create never reached Keycloak.
                retry(operation, now, "CREATE_UNOBSERVED");
            }
            return false;
        }
        KeycloakUser identity = pending.get();
        if (identity.enabled() || identity.emailVerified() || identity.email() == null
                || !operation.addressKey().equals(EmailTokenService.hash(identity.email()))
                || users.existsById(identity.id())
                || (operation.userId() != null && !operation.userId().equals(identity.id()))) {
            terminal(operation, "OWNERSHIP_UNPROVEN");
            return false;
        }
        if (operation.userId() == null) {
            operations.transition(operation.id(), identity.id(), "CLEANING");
            return true;
        }
        try {
            keycloak.deleteUser(identity.id());
        } catch (EntityNotFoundException alreadyGone) {
            // Deletion may have completed after a previous timeout.
        }
        operations.finish(operation.id(), "CLEANED", "OWNED_IDENTITY_REMOVED");
        return false;
    }

    private void retry(Operation operation, Instant now, String outcome) {
        int attempt = operation.attempts() + 1;
        if (attempt >= 8) {
            operations.retry(operation.id(), attempt, now, outcome);
            terminal(operation, outcome);
        } else {
            operations.retry(operation.id(), attempt, now.plusSeconds(30L << (attempt - 1)), outcome);
        }
    }

    private void terminal(Operation operation, String outcome) {
        operations.finish(operation.id(), "FAILED", outcome);
        log.warn("Patient provisioning operation {} requires review ({})", operation.id(), outcome);
    }
}
