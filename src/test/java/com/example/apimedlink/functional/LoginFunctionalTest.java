package com.example.apimedlink.functional;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * MLink-55: {@code POST /api/auth/login} against the real Keycloak (endpoint 5 in plan.md).
 * The browser sends an email and a password to our API; the API asks Keycloak (password grant)
 * and opens a session. No Keycloak page, link or token ever reaches the browser.
 */
class LoginFunctionalTest extends FunctionalTestBase {

    static final String PASSWORD = "Login-Pass-2026!";

    final KeycloakConsole console = new KeycloakConsole();

    @Test
    void browserReplaysOnlyTwoProvenStaleWritesAfterSessionRotation() throws Exception {
        String driver = System.getenv("MEDLINK_CSRF_BROWSER_DRIVER");
        org.junit.jupiter.api.Assumptions.assumeTrue(driver != null && !driver.isBlank(),
                "Set MEDLINK_CSRF_BROWSER_DRIVER to the dashboard Chromium regression");
        String email = uniqueEmail("browser-csrf");
        String replacement = uniqueEmail("browser-csrf-replacement");
        console.createUser(replacement, PASSWORD);
        console.createUser(email, PASSWORD);
        ProcessBuilder builder = new ProcessBuilder("python3", driver, appUrl(""));
        builder.environment().put("MEDLINK_CSRF_TEST_EMAIL", email);
        builder.environment().put("MEDLINK_CSRF_REPLACEMENT_EMAIL", replacement);
        builder.environment().put("MEDLINK_CSRF_TEST_PASSWORD", PASSWORD);
        builder.redirectErrorStream(true);
        Process browser = builder.start();
        if (!browser.waitFor(90, java.util.concurrent.TimeUnit.SECONDS)) {
            browser.destroyForcibly();
            throw new AssertionError("Chromium CSRF regression timed out");
        }
        assertThat(browser.exitValue())
                .as("Chromium CSRF regression, redacted status: %s", new String(browser.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8))
                .isZero();
    }

    @Test
    void csrfBootstrapPublishesTheWriteContextContractAndCookie() throws Exception {
        Browser browser = new Browser();

        HttpResponse<String> response = browser.call("/api/auth/csrf");

        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.headers().firstValue("X-MedLink-Write-Context-Contract")).contains("1");
        assertThat(browser.cookies.value("MEDLINK-WRITE-CONTEXT")).isNotBlank();
    }

    @Test
    void aQueuedWriteReplayedAfterAnAccountSwitchIsRefused() throws Exception {
        String first = uniqueEmail("context-first");
        String second = uniqueEmail("context-second");
        console.createUser(first, PASSWORD);
        console.createUser(second, PASSWORD);
        Browser browser = new Browser();
        assertThat(browser.apiLogin(first, PASSWORD).statusCode()).isEqualTo(200);
        String originalContext = browser.cookies.value("MEDLINK-WRITE-CONTEXT");
        assertThat(originalContext).isNotBlank();

        assertThat(browser.logout().statusCode()).isEqualTo(204);
        assertThat(browser.apiLogin(second, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(browser.cookies.value("MEDLINK-WRITE-CONTEXT")).isNotEqualTo(originalContext);

        HttpResponse<String> replay = browser.postWithContext("/api/auth/logout", "", originalContext);

        assertThat(replay.statusCode()).isEqualTo(403);
        assertThat(Browser.json(replay).get("code")).isEqualTo("AUTH_CONTEXT_CHANGED");
        assertThat(browser.call("/api/auth/me").statusCode()).as("the second session stays open").isEqualTo(200);
    }

    @Test
    void successfulLoginAndLogoutInvalidateTheBrowserCsrfCookie() throws Exception {
        String email = uniqueEmail("csrf-rotation");
        console.createUser(email, PASSWORD);
        Browser browser = new Browser();
        browser.call("/api/auth/csrf");
        String anonymous = browser.cookies.value("XSRF-TOKEN");
        assertThat(anonymous).isNotEmpty();

        assertThat(browser.apiLogin(email, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(browser.cookies.value("XSRF-TOKEN")).isNull();
        browser.call("/api/auth/csrf");
        assertThat(browser.cookies.value("XSRF-TOKEN")).isNotEmpty().isNotEqualTo(anonymous);

        assertThat(browser.logout().statusCode()).isEqualTo(204);
        assertThat(browser.cookies.value("XSRF-TOKEN")).isNull();
        assertThat(browser.call("/api/auth/me").statusCode()).isEqualTo(401);
    }

    @Test
    void aVerifiedPatientLogsInAndGetsASession() throws Exception {
        String email = uniqueEmail("login");
        UUID id = console.createUser(email, PASSWORD);
        Browser browser = new Browser();

        HttpResponse<String> response = browser.apiLogin(email, PASSWORD);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains("\"user\"", "\"id\":\"" + id + "\"", "\"email\":\"" + email + "\"")
                .as("only our three roles, not Keycloak's built-in ones")
                .contains("\"roles\":[\"PATIENT\"]");
        assertThat(browser.call("/api/users/_health").statusCode()).as("the session works").isEqualTo(200);
    }

    @Test
    void anAccountWithoutAnApplicationRoleLeavesNoSessionAnywhere() throws Exception {
        String email = uniqueEmail("login-no-role");
        UUID id = console.createUserInGroups(email, PASSWORD, List.of());
        Browser browser = new Browser();

        HttpResponse<String> response = browser.apiLogin(email, PASSWORD);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(Browser.json(response).get("code")).isEqualTo("ACCOUNT_SETUP_INCOMPLETE");
        assertThat(browser.call("/api/auth/me").statusCode()).isEqualTo(401);
        assertThat(console.sessions(id)).isEmpty();
    }

    @Test
    void noTokenReachesTheBrowser() throws Exception {
        String email = uniqueEmail("login-token");
        console.createUser(email, PASSWORD);

        HttpResponse<String> response = new Browser().apiLogin(email, PASSWORD);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).doesNotContain("access_token", "refresh_token", "id_token", "eyJ");
        assertThat(response.headers().allValues("Set-Cookie")).noneMatch(c -> c.contains("eyJ"));
    }

    @Test
    void theSessionIdChangesAtLogin() throws Exception {
        String email = uniqueEmail("login-fixation");
        console.createUser(email, PASSWORD);
        Browser browser = new Browser();
        browser.apiLogin(email, PASSWORD);
        String first = browser.cookies.value("JSESSIONID");

        browser.apiLogin(email, PASSWORD);

        assertThat(first).isNotNull();
        assertThat(browser.cookies.value("JSESSIONID")).isNotEqualTo(first);
    }

    @Test
    void aWrongPasswordAndAnUnknownEmailGetTheSameAnswer() throws Exception {
        String email = uniqueEmail("login-wrong");
        console.createUser(email, PASSWORD);
        Browser browser = new Browser();

        HttpResponse<String> wrongPassword = browser.apiLogin(email, "Wrong-Pass-2026!");
        HttpResponse<String> unknownEmail = browser.apiLogin(uniqueEmail("nobody"), PASSWORD);

        assertThat(wrongPassword.statusCode()).isEqualTo(401);
        assertThat(wrongPassword.body())
                .contains("\"code\":\"INVALID_CREDENTIALS\"",
                        "E-mail ou mot de passe incorrect, ou compte temporairement verrouillé.");
        assertThat(unknownEmail.statusCode()).isEqualTo(401);
        assertThat(withoutTimestamp(unknownEmail.body())).isEqualTo(withoutTimestamp(wrongPassword.body()));
        assertThat(browser.call("/api/users/_health").statusCode()).as("no session").isEqualTo(401);
    }

        @Test
    void aLockedAccountGetsTheSameAnswerAsAWrongPassword() throws Exception {
        String email = uniqueEmail("login-locked");
        UUID id = console.createUser(email, PASSWORD);
        HttpResponse<String> wrongPassword = null;
        for (int attempt = 1; attempt <= 5; attempt++) {
            // A person's pace: faster than one try per second, Keycloak's quick-login guard locks sooner
            Thread.sleep(1_200);
            wrongPassword = new Browser().apiLogin(email, "Wrong-Pass-" + attempt + "!");
        }
        assertThat(console.lockout(id).get("disabled")).as("locked after 5 wrong passwords").isEqualTo(true);
        Browser browser = new Browser();

        HttpResponse<String> rightPasswordWhileLocked = browser.apiLogin(email, PASSWORD);

        assertThat(rightPasswordWhileLocked.statusCode()).isEqualTo(401);
        assertThat(withoutTimestamp(rightPasswordWhileLocked.body()))
                .as("a locked account must look exactly like a wrong password (decided on MLink-55)")
                .isEqualTo(withoutTimestamp(wrongPassword.body()));
        assertThat(rightPasswordWhileLocked.body()).contains("compte temporairement verrouillé");
        assertThat(browser.call("/api/users/_health").statusCode()).as("no session").isEqualTo(401);
    }

    @Test
    void anUnverifiedEmailIsRefusedAndLeavesNoSessionAnywhere() throws Exception {
        String email = uniqueEmail("login-unverified");
        UUID id = console.createUser(email, PASSWORD, false);
        Browser browser = new Browser();

        HttpResponse<String> response = browser.apiLogin(email, PASSWORD);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("\"code\":\"EMAIL_NOT_VERIFIED\"");
        assertThat(browser.call("/api/users/_health").statusCode()).as("no API session").isEqualTo(401);
        assertThat(console.sessions(id)).as("Keycloak accepted the password: its session is ended again").isEmpty();
    }

    @Test
    void aDisabledAccountIsRefused() throws Exception {
        String email = uniqueEmail("login-disabled");
        UUID id = console.createUser(email, PASSWORD);
        console.disable(id);
        Browser browser = new Browser();

        HttpResponse<String> response = browser.apiLogin(email, PASSWORD);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("\"code\":\"ACCOUNT_DISABLED\"");
        assertThat(browser.call("/api/users/_health").statusCode()).as("no session").isEqualTo(401);
    }

    @Test
    void theLoginNeedsTheCsrfHeader() throws Exception {
        String email = uniqueEmail("login-csrf");
        console.createUser(email, PASSWORD);
        Browser browser = new Browser();
        browser.call("/api/auth/csrf");

        HttpResponse<String> response = browser.post(
                "/api/auth/login", "{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}", false);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(Browser.json(response).get("code")).isEqualTo("FORBIDDEN");
        assertThat(browser.call("/api/users/_health").statusCode()).as("no session").isEqualTo(401);
    }

    private static String withoutTimestamp(String body) {
        return body.replaceAll("\"timestamp\":\"[^\"]*\"", "");
    }
}
