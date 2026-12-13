package com.example.apimedlink.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import com.example.apimedlink.TestcontainersConfiguration;
import com.example.apimedlink.exception.KeycloakUnavailableException;
import com.example.apimedlink.fixture.StagingFixtures;
import com.example.apimedlink.model.Patient;
import com.example.apimedlink.repository.PatientRepository;
import com.example.apimedlink.repository.PractitionerRepository;
import com.example.apimedlink.repository.UserRepository;
import com.example.apimedlink.service.AdminUserService;
import com.example.apimedlink.service.ConsentPolicy;
import com.example.apimedlink.service.KeycloakAdminService;
import com.example.apimedlink.service.PatientProvisioningRecovery;
import com.example.apimedlink.service.RegistrationService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(properties = "app.patient-provisioning.poll-interval=1h")
@Import(TestcontainersConfiguration.class)
class PatientProvisioningFunctionalTest {

    @DynamicPropertySource
    static void servicePorts(DynamicPropertyRegistry registry) {
        FunctionalTestBase.appProperties(registry);
    }

    @Autowired
    RegistrationService registrations;
    @Autowired
    PatientProvisioningRecovery recovery;
    @Autowired
    PatientRepository patients;
    @Autowired
    JdbcTemplate db;

    @Autowired
    DataSource dataSource;
    @Autowired
    TransactionTemplate transactions;
    @Autowired
    AdminUserService invitations;
    @Autowired
    UserRepository users;
    @Autowired
    PractitionerRepository practitioners;

    @MockitoSpyBean
    KeycloakAdminService keycloak;

    @Test
    void anAmbiguousCreateAndFailedCompensationCanBeRecoveredFromTheStoredOperation() throws Exception {
        String email = FunctionalTestBase.uniqueEmail("provision-timeout");
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new KeycloakUnavailableException("synthetic response lost after commit");
        }).when(keycloak).createPendingPatient(anyString(), eq(email), anyString(), anyString());
        doThrow(new KeycloakUnavailableException("synthetic delete unavailable")).doCallRealMethod()
                .when(keycloak).deleteUser(any(UUID.class));

        assertThatThrownBy(() -> register(email)).isInstanceOf(KeycloakUnavailableException.class);
        var identity = keycloak.findByEmail(email).orElseThrow();
        assertThat(identity.enabled()).isFalse();
        assertThat(storedState(identity.id())).isEqualTo("CLEANING");

        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Void> poll = () -> {
                recovery.runDue(Instant.now().plusSeconds(120));
                return null;
            };
            for (var result : pool.invokeAll(java.util.List.of(poll, poll), 30, TimeUnit.SECONDS)) {
                result.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(storedState(identity.id())).isEqualTo("CLEANED");
        assertThat(keycloak.findByEmail(email)).isEmpty();
        assertThat(patients.existsById(identity.id())).isFalse();
    }

    @Test
    void aLostFinalizationResponseRecoversWithOneVerificationLink() {
        String email = FunctionalTestBase.uniqueEmail("provision-finalize");
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new KeycloakUnavailableException("synthetic response lost after rename");
        }).doCallRealMethod().when(keycloak).finishPatientProvisioning(any(), anyString(), eq(email));

        register(email);
        var identity = keycloak.findByEmail(email).orElseThrow();
        assertThat(storedState(identity.id())).isEqualTo("FINALIZING");
        assertThat(identity.emailVerified()).isFalse();
        assertThat(patients.existsById(identity.id())).isTrue();

        Instant retryAt = Instant.now().plusSeconds(120);
        recovery.runDue(retryAt);
        recovery.runDue(retryAt);
        assertThat(storedState(identity.id())).isEqualTo("COMPLETE");
        assertThat(db.queryForObject("select count(*) from verification_email_outbox where user_id = ?",
                Integer.class, identity.id())).isEqualTo(1);
    }

    @Test
    void concurrentRequestsReserveOnlyOneIdentityAndPreserveConsent() throws Exception {
        String email = FunctionalTestBase.uniqueEmail("provision-concurrent");
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Void> submit = () -> {
                register(email);
                return null;
            };
            for (var result : pool.invokeAll(java.util.List.of(submit, submit), 30, TimeUnit.SECONDS)) {
                result.get();
            }
        } finally {
            pool.shutdownNow();
        }
        var identity = keycloak.findByEmail(email).orElseThrow();
        assertThat(identity.enabled()).isTrue();
        assertThat(identity.emailVerified()).isFalse();
        assertThat(storedState(identity.id())).isEqualTo("COMPLETE");
        assertThat(patients.findById(identity.id()).orElseThrow().getConsentVersion())
                .isEqualTo(ConsentPolicy.CURRENT_VERSION);
        assertThat(db.queryForObject("select count(*) from verification_email_outbox where user_id = ?",
                Integer.class, identity.id())).isEqualTo(1);
    }

    @Test
    void stagingFixtureSeedIsIdempotentAndVerifyOnlyRefusesProduction() throws Exception {
        String domain = "fixture-" + UUID.randomUUID() + ".example.com";
        var environment = new MockEnvironment()
                .withProperty("app.frontend-url", "https://staging.med-l.ink")
                .withProperty("APP_PUBLIC_URL", "https://staging.med-l.ink")
                .withProperty("STAGING_FIXTURE_APPROVED", "true")
                .withProperty("STAGING_FIXTURE_MAIL_DOMAIN", domain)
                .withProperty("STAGING_FIXTURE_SLOT_DATE", LocalDate.now().plusDays(2).toString())
                .withProperty("STAGING_FIXTURE_PATIENT_PASSWORD", SignupFunctionalTest.PASSWORD)
                .withProperty("STAGING_FIXTURE_ALTERNATE_PASSWORD", "Alternate-" + UUID.randomUUID() + "!");
        environment.setActiveProfiles("staging", "staging-fixtures", "prod");

        var fixtures = new StagingFixtures(environment, dataSource, db, transactions, keycloak,
                registrations, invitations, users, patients, practitioners);

        assertThatThrownBy(() -> fixtures.run(null)).isInstanceOf(IllegalStateException.class);
        assertThat(fixtureAccounts(domain)).isZero();
        environment.setActiveProfiles("staging", "staging-fixtures");

        fixtures.run(null);
        fixtures.run(null);
        assertThat(fixtureAccounts(domain)).isEqualTo(4);
        environment.setProperty("STAGING_FIXTURE_VERIFY_ONLY", "true");
        fixtures.run(null);
        assertThat(fixtureAccounts(domain)).isEqualTo(4);
    }

    private int fixtureAccounts(String domain) {
        return db.queryForObject("select count(*) from users where split_part(email, '@', 2) = ?",
                Integer.class, domain);
    }

    private String storedState(UUID identity) {
        return db.queryForObject("select state from patient_provisioning_operations where user_id = ?",
                String.class, identity);
    }

    private void register(String email) {
        Patient profile = new Patient("Synthetic", "Patient", LocalDate.of(1990, 4, 12), null, null);
        profile.setConsentVersion(ConsentPolicy.CURRENT_VERSION);
        profile.setConsentedAt(Instant.now());
        registrations.register(email, SignupFunctionalTest.PASSWORD, profile);
    }
}
