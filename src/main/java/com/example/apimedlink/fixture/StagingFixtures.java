package com.example.apimedlink.fixture;

import com.example.apimedlink.model.Patient;
import com.example.apimedlink.repository.PatientRepository;
import com.example.apimedlink.repository.PractitionerRepository;
import com.example.apimedlink.repository.UserRepository;
import com.example.apimedlink.security.Roles;
import com.example.apimedlink.service.AdminUserService;
import com.example.apimedlink.service.ConsentPolicy;
import com.example.apimedlink.service.KeycloakAdminService;
import com.example.apimedlink.service.RegistrationService;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Optional staging profile for synthetic accounts and a practice schedule. */
@Component
@Profile("staging-fixtures")
public class StagingFixtures implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StagingFixtures.class);
    private static final String STAGING_URL = "https://staging.med-l.ink";
    private static final String FIRST_NAME = "Synthetic";
    private static final String LAST_NAME = "Fixture";
    private static final UUID CLINIC = UUID.fromString("8dba7b87-2396-4997-8c0e-e117942392bd");
    private static final UUID SPECIALTY = UUID.fromString("4e990390-317f-47c2-a1b2-cc64b8ced148");
    private static final UUID SLOT = UUID.fromString("45944114-2179-4c80-bbbd-f688bf33cb41");
    private static final ZoneId TUNIS = ZoneId.of("Africa/Tunis");

    private final Environment environment;
    private final DataSource dataSource;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final KeycloakAdminService keycloak;
    private final RegistrationService registration;
    private final AdminUserService invitations;
    private final UserRepository users;
    private final PatientRepository patients;
    private final PractitionerRepository practitioners;

    public StagingFixtures(Environment environment, DataSource dataSource, JdbcTemplate db, TransactionTemplate tx,
            KeycloakAdminService keycloak, RegistrationService registration, AdminUserService invitations,
            UserRepository users, PatientRepository patients, PractitionerRepository practitioners) {
        this.environment = environment;
        this.dataSource = dataSource;
        this.db = db;
        this.tx = tx;
        this.keycloak = keycloak;
        this.registration = registration;
        this.invitations = invitations;
        this.users = users;
        this.patients = patients;
        this.practitioners = practitioners;
    }

    @Override
    public void run(ApplicationArguments arguments) throws SQLException {
        requireStaging(environment);
        String domain = environment.getProperty("STAGING_FIXTURE_MAIL_DOMAIN", "");
        if (!domain.matches("[a-z0-9]+(?:[.-][a-z0-9]+)*\\.[a-z]{2,63}") || domain.length() > 200) {
            throw new IllegalStateException("An approved controlled fixture mail domain is required");
        }
        boolean verifyOnly = environment.getProperty("STAGING_FIXTURE_VERIFY_ONLY", Boolean.class, false);
        LocalDate day = LocalDate.parse(environment.getRequiredProperty("STAGING_FIXTURE_SLOT_DATE"));

        // This connection owns only the advisory lock. Application transactions commit independently.
        try (var lock = dataSource.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement();
                    var result = statement.executeQuery("SELECT pg_try_advisory_xact_lock(7103, 198)")) {
                if (!result.next() || !result.getBoolean(1)) {
                    throw new IllegalStateException("A staging fixture operation is in progress");
                }
                provision(domain, day, verifyOnly);
            } finally {
                lock.rollback();
            }
        }
    }

    static void requireStaging(Environment environment) {
        if (!environment.matchesProfiles("staging & !prod & !production & !dev & !test")
                || !STAGING_URL.equals(environment.getProperty("app.frontend-url"))
                || !STAGING_URL.equals(environment.getProperty("APP_PUBLIC_URL"))
                || !environment.getProperty("STAGING_FIXTURE_APPROVED", Boolean.class, false)) {
            throw new IllegalStateException("Staging fixtures require the approved staging environment");
        }
    }

    private void provision(String domain, LocalDate day, boolean verifyOnly) {
        if (!verifyOnly) {
            tx.executeWithoutResult(status -> {
                db.update("INSERT INTO clinics (id, name, city) VALUES (?, 'Synthetic Fixture Clinic', 'Tunis') "
                        + "ON CONFLICT (id) DO NOTHING", CLINIC);
                db.update("INSERT INTO specialties (id, name) VALUES (?, 'Synthetic Fixture Specialty') "
                        + "ON CONFLICT (id) DO NOTHING", SPECIALTY);
            });
        }
        boolean validReferenceData = Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM clinics c CROSS JOIN specialties sp
                    WHERE c.id = ? AND c.name = 'Synthetic Fixture Clinic' AND c.city = 'Tunis'
                      AND sp.id = ? AND sp.name = 'Synthetic Fixture Specialty'
                )
                """, Boolean.class, CLINIC, SPECIALTY));
        if (!validReferenceData) {
            throw new IllegalStateException("Fixture reference data conflict");
        }
        UUID patient = account("patient", domain, "/patients", () -> register("patient", domain), verifyOnly);
        UUID alternate = account("alternate", domain, "/patients", () -> register("alternate", domain), verifyOnly);
        UUID practitioner = account("practitioner", domain, "/practitioners",
                () -> invitations.create(address("practitioner", domain), FIRST_NAME, LAST_NAME,
                        Roles.PRACTITIONER, SPECIALTY, Set.of(CLINIC)), verifyOnly);
        account("staff", domain, "/administrative-staff",
                () -> invitations.create(address("staff", domain), FIRST_NAME, LAST_NAME,
                        Roles.ADMINISTRATIVE_STAFF, null, Set.of()), verifyOnly);

        if (!patients.existsById(patient) || !patients.existsById(alternate)
                || !practitioners.existsById(practitioner)) {
            throw new IllegalStateException("Fixture profile integrity check failed");
        }
        var starts = day.atTime(LocalTime.of(10, 0)).atZone(TUNIS).toOffsetDateTime();
        if (!verifyOnly) {
            db.update("""
                    INSERT INTO slots (id, practitioner_id, clinic_id, starts_at, ends_at, status)
                    VALUES (?, ?, ?, ?, ?, 'FREE') ON CONFLICT (id) DO NOTHING
                    """, SLOT, practitioner, CLINIC, starts, starts.plusMinutes(30));
        }
        Boolean valid = db.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM slots s
                    JOIN clinics c ON c.id = s.clinic_id
                    JOIN practitioners p ON p.id = s.practitioner_id
                    JOIN specialties sp ON sp.id = p.specialty_id
                    WHERE s.id = ? AND p.id = ? AND c.id = ? AND sp.id = ?
                      AND c.name = 'Synthetic Fixture Clinic' AND sp.name = 'Synthetic Fixture Specialty'
                      AND s.starts_at = ? AND s.ends_at = ?
                )
                """, Boolean.class, SLOT, practitioner, CLINIC, SPECIALTY, starts, starts.plusMinutes(30));
        if (!Boolean.TRUE.equals(valid)) {
            throw new IllegalStateException("Fixture schedule integrity check failed");
        }
        log.info("Staging fixture identity, profile and schedule integrity verified");
    }

    private UUID account(String kind, String domain, String group, Runnable create, boolean verifyOnly) {
        String email = address(kind, domain);
        if (!verifyOnly && users.findByEmail(email).isEmpty() && keycloak.findByEmail(email).isEmpty()) {
            create.run();
        }
        var local = users.findByEmail(email).orElseThrow(() -> new IllegalStateException("Fixture profile missing"));
        var remote = keycloak.searchUsers(email, 0, 20).items().stream()
                .filter(entry -> email.equals(entry.user().email())).findFirst()
                .orElseThrow(() -> new IllegalStateException("Fixture identity missing"));
        if (!local.getId().equals(remote.user().id()) || !email.equals(local.getUsername())
                || !group.equals(remote.groupPath()) || !FIRST_NAME.equals(remote.user().firstName())
                || !LAST_NAME.equals(remote.user().lastName())) {
            throw new IllegalStateException("Fixture identity or group conflict");
        }
        return local.getId();
    }

    private void register(String kind, String domain) {
        String password = environment.getProperty("STAGING_FIXTURE_" + kind.toUpperCase(java.util.Locale.ROOT) + "_PASSWORD", "");
        if (password.length() < 12) {
            throw new IllegalStateException("Required staging fixture password is missing or too short");
        }
        var patient = new Patient(FIRST_NAME, LAST_NAME, LocalDate.of(1990, 1, 1), null, null);
        patient.setConsentVersion(ConsentPolicy.CURRENT_VERSION);
        patient.setConsentedAt(Instant.now());
        registration.register(address(kind, domain), password, patient);
    }

    private static String address(String kind, String domain) {
        return "medlink-fixture-" + kind + "@" + domain;
    }
}
