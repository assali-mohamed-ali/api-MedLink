package com.example.apimedlink.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.example.apimedlink.model.Clinic;
import com.example.apimedlink.model.Specialty;
import com.example.apimedlink.repository.ClinicRepository;
import com.example.apimedlink.repository.SpecialtyRepository;
import com.example.apimedlink.security.Roles;
import com.example.apimedlink.service.AdminUserService;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Exercises the built dashboard with the disposable API, Keycloak, PostgreSQL and Mailpit. */
class PatientBrowserFunctionalTest extends FunctionalTestBase {

    @Autowired
    AdminUserService invitations;
    @Autowired
    ClinicRepository clinics;
    @Autowired
    SpecialtyRepository specialties;

    @Test
    void aPatientRegistersActivatesAndUsesTheirDashboard() throws Exception {
        runJourney(browserDriver(), null, null);
    }

    @Test
    void invitedProfessionalsActivateEnrolMfaAndAccessOnlyTheirWorkspace() throws Exception {
        String driver = browserDriver();
        String practitioner = uniqueEmail("browser-practitioner");
        String staff = uniqueEmail("browser-staff");
        var clinic = clinics.save(new Clinic("Synthetic Browser Clinic", "Tunis"));
        var specialty = specialties.save(new Specialty("Synthetic Browser " + practitioner.split("@")[0]));
        invitations.create(practitioner, "Synthetic", "Practitioner", Roles.PRACTITIONER,
                specialty.getId(), Set.of(clinic.getId()));
        invitations.create(staff, "Synthetic", "Staff", Roles.ADMINISTRATIVE_STAFF, null, Set.of());

        runJourney(driver, practitioner, staff);
    }

    private static String browserDriver() {
        String driver = System.getenv("MEDLINK_DASHBOARD_JOURNEY_DRIVER");
        assumeTrue(driver != null && !driver.isBlank(),
                "Set MEDLINK_DASHBOARD_JOURNEY_DRIVER to the built-dashboard regression");
        return driver;
    }

    private static void runJourney(String driver, String practitioner, String staff) throws Exception {
        var command = new ProcessBuilder("python3", "-u", driver, appUrl(""),
                "http://localhost:" + MAILPIT.getMappedPort(8025)).redirectErrorStream(true);
        if (practitioner != null && staff != null) {
            command.environment().put("MEDLINK_BROWSER_PRACTITIONER", practitioner);
            command.environment().put("MEDLINK_BROWSER_STAFF", staff);
        }
        command.environment().put("MEDLINK_BROWSER_CLOCK", Long.toString(CLOCK.millis()));
        Process browser = command.start();
        if (!browser.waitFor(210, TimeUnit.SECONDS)) {
            browser.destroyForcibly();
            throw new AssertionError("Dashboard authentication journeys timed out");
        }

        String summary = new String(browser.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(browser.exitValue()).as("Dashboard authentication journeys: %s", summary).isZero();
        System.out.print(summary);
    }
}
