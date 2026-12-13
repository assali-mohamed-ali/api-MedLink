package com.example.apimedlink.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Exercises the built dashboard with the disposable API, Keycloak, PostgreSQL and Mailpit. */
class PatientBrowserFunctionalTest extends FunctionalTestBase {

    @Test
    void aPatientRegistersActivatesAndUsesTheirDashboard() throws Exception {
        String driver = System.getenv("MEDLINK_DASHBOARD_JOURNEY_DRIVER");
        assumeTrue(driver != null && !driver.isBlank(),
                "Set MEDLINK_DASHBOARD_JOURNEY_DRIVER to the built-dashboard regression");

        Process browser = new ProcessBuilder("python3", "-u", driver, appUrl(""),
                "http://localhost:" + MAILPIT.getMappedPort(8025)).redirectErrorStream(true).start();
        if (!browser.waitFor(150, TimeUnit.SECONDS)) {
            browser.destroyForcibly();
            throw new AssertionError("Dashboard patient journey timed out");
        }

        String summary = new String(browser.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(browser.exitValue()).as("Dashboard patient journey: %s", summary).isZero();
    }
}
