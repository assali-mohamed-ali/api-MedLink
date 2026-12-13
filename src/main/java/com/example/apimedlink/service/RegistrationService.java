package com.example.apimedlink.service;

import com.example.apimedlink.exception.EmailTakenException;
import com.example.apimedlink.model.Patient;
import com.example.apimedlink.repository.PatientProvisioningStore;
import com.example.apimedlink.repository.PatientRepository;
import com.example.apimedlink.repository.UserRepository;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Patient signup reserves a durable operation before contacting Keycloak. An owned,
 * incomplete identity stays disabled until its patient profile and consent are durable.
 */
@Service
public class RegistrationService {

    static final String PATIENTS_GROUP = "/patients";

    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);

    private final KeycloakAdminService keycloak;
    private final UserRepository users;
    private final PatientRepository patients;
    private final PatientProvisioningStore operations;
    private final PatientProvisioningRecovery recovery;
    private final MailService mail;
    private final MailThrottle throttle;
    private final TransactionTemplate tx;
    private final ConsentPolicy consent;

    public RegistrationService(
            KeycloakAdminService keycloak,
            UserRepository users,
            PatientRepository patients,
            PatientProvisioningStore operations,
            PatientProvisioningRecovery recovery,
            MailService mail,
            MailThrottle throttle,
            TransactionTemplate tx,
            ConsentPolicy consent) {
        this.keycloak = keycloak;
        this.users = users;
        this.patients = patients;
        this.operations = operations;
        this.recovery = recovery;
        this.mail = mail;
        this.throttle = throttle;
        this.tx = tx;
        this.consent = consent;
    }

    /**
     * Creates the patient, or, when the email already has an account, creates nothing and warns
     * that account's owner. Both end the same way for the caller.
     *
     * @param profile a new patient without id or email: both come from the Keycloak account created here
     */
    public void register(String email, String password, Patient profile) {
        // US-04: before anything else, and the same answer whether or not the email has an account
        consent.check(profile.getConsentVersion());
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(normalized) || users.existsByUsername(normalized)) {
            warnOwner(normalized);
            return;
        }
        UUID operation = UUID.randomUUID();
        if (!operations.begin(operation, EmailTokenService.hash(normalized))) {
            return; // Another request or the worker owns this registration.
        }
        try {
            tx.executeWithoutResult(status -> {
                // This lock also excludes cleanup if the provider takes longer than the initial delay.
                operations.lock(operation).orElseThrow();
                if (keycloak.findUserByUsername(normalized).isPresent()) {
                    throw new EmailTakenException();
                }
                UUID id = keycloak.createPendingPatient(PatientProvisioningRecovery.marker(operation),
                        normalized, profile.getFirstName(), profile.getLastName());
                keycloak.setPassword(id, password);
                profile.setId(id);
                profile.setUsername(normalized);
                profile.setEmail(normalized);
                patients.saveAndFlush(profile);
                operations.transition(operation, id, "FINALIZING");
            });
        } catch (EmailTakenException duplicate) {
            operations.finish(operation, "CLEANED", "IDENTITY_CONFLICT");
            warnOwner(normalized);
            return;
        } catch (RuntimeException failed) {
            recovery.reconcile(operation);
            throw failed;
        }
        recovery.reconcile(operation);
    }

    /** One warning per address per interval; a mail failure is only logged, like every mail here. */
    private void warnOwner(String email) {
        if (!throttle.allow("signup-attempt", email)) {
            return;
        }
        try {
            mail.sendSignupAttemptOnExistingAccount(email);
        } catch (MailException e) {
            log.warn("Sign-up attempt warning could not be sent ({})", e.getClass().getSimpleName());
        }
    }
}
