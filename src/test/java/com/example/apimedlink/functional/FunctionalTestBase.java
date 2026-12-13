package com.example.apimedlink.functional;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.apimedlink.TestcontainersConfiguration;
import com.example.apimedlink.document.DocumentProperties;
import com.example.apimedlink.document.DocumentStorage;
import com.example.apimedlink.document.MinioDocumentStorage;
import com.example.apimedlink.service.Totp;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.CookieHandler;
import java.net.HttpCookie;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

/**
 * Functional tests: the real API on a real port, a real Keycloak (same image and realm file as
 * dev), a real database. A test acts like a browser (cookies, our login endpoint, CSRF header)
 * and like an admin in the Keycloak console (its admin REST API). Nothing is mocked.
 *
 * <p>One Keycloak for every functional test class: subclasses share the container and the Spring
 * context, so it starts once per test run.
 *
 * <p>The API's clock is {@link #CLOCK}: real time, shifted forward by the tests. Each staff login moves it to
 * the next 30-second code (a code works once), and a test can let the 15-minute code lock run out.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@Import({
    TestcontainersConfiguration.class,
    FunctionalTestBase.ShiftedClockConfig.class,
    FunctionalTestBase.DocumentStorageConfig.class
})
public abstract class FunctionalTestBase {

    static final String BFF_SECRET = "functional-bff-secret";
    static final String ADMIN_CLIENT_SECRET = "functional-admin-secret";
    /** Password of the realm's dev users (staff.dev, practitioner.dev, patient.dev) in these tests. */
    static final String DEV_USERS_PASSWORD = "Functional-Dev-2026!";
    static final int APP_PORT = freePort();

    static final GenericContainer<?> KEYCLOAK = new GenericContainer<>("quay.io/keycloak/keycloak:26.7.5")
            .withCommand("start-dev", "--import-realm")
            .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
            .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", "admin")
            .withEnv("KC_BFF_CLIENT_SECRET", BFF_SECRET)
            .withEnv("KC_ADMIN_CLIENT_SECRET", ADMIN_CLIENT_SECRET)
            .withEnv("KC_BFF_BASE_URL", "http://localhost:" + APP_PORT)
            .withEnv("KC_DEV_USERS_PASSWORD", DEV_USERS_PASSWORD)
            .withCopyFileToContainer(
                    MountableFile.forHostPath("keycloak/realm-medlink.json"),
                    "/opt/keycloak/data/import/realm-medlink.json")
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/realms/medlink").forPort(8080).withStartupTimeout(Duration.ofMinutes(4)));

    /** Catches every mail the API sends, like Mailpit in dev (same image). */
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.27.10")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025));

    static {
        KEYCLOAK.start();
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void appProperties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> APP_PORT);
        registry.add("keycloak.public-url", FunctionalTestBase::keycloakUrl);
        registry.add("keycloak.internal-url", FunctionalTestBase::keycloakUrl);
        registry.add("keycloak.client-secret", () -> BFF_SECRET);
        registry.add("keycloak.admin.client-secret", () -> ADMIN_CLIENT_SECRET);
        registry.add("spring.mail.host", () -> "localhost");
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        // Renew the access token on every call (any skew above its 5-minute life), so a test sees
        // at its next call what production sees within 5 minutes
        registry.add("app.session.token-renewal-skew", () -> "10m");
    }

    static String keycloakUrl() {
        return "http://localhost:" + KEYCLOAK.getMappedPort(8080);
    }

    // ---- the clock -----------------------------------------------------------------------------

    static final ShiftedClock CLOCK = new ShiftedClock();

    /** Real time plus a shift that only grows: the API never sees time go back. */
    static final class ShiftedClock extends Clock {

        private final AtomicLong shiftMillis = new AtomicLong();

        void advance(Duration duration) {
            shiftMillis.addAndGet(duration.toMillis());
        }

        /** The code an authenticator app shows 30 seconds from now: a step no earlier login used. */
        String nextCode(byte[] secret) {
            advance(Duration.ofSeconds(30)); // one TOTP step
            return Totp.code(secret, Totp.step(instant()));
        }

        @Override
        public Instant instant() {
            return Instant.now().plusMillis(shiftMillis.get());
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ShiftedClockConfig {
        @Bean
        @Primary
        Clock shiftedClock() {
            return CLOCK;
        }
    }

    /**
     * The real MinIO adapter, started on the first document operation. Document tests share the one
     * functional-test Spring context, so they cannot add a second @DynamicPropertySource context:
     * that would create a second API on the same DEFINED_PORT. A non-document test never performs a
     * storage operation, so it never starts the container.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class DocumentStorageConfig {
        @Bean
        @Primary
        DocumentStorage lazyDocumentStorage() {
            return new LazyMinioStorage();
        }
    }

    static final class LazyMinioStorage implements DocumentStorage {

        private volatile DocumentStorage delegate;

        private DocumentStorage delegate() {
            DocumentStorage current = delegate;
            if (current == null) {
                synchronized (this) {
                    current = delegate;
                    if (current == null) {
                        current = new MinioDocumentStorage(new DocumentProperties.Storage(
                                TestcontainersConfiguration.minioEndpoint(),
                                TestcontainersConfiguration.MINIO_ACCESS_KEY,
                                TestcontainersConfiguration.MINIO_SECRET_KEY,
                                TestcontainersConfiguration.MINIO_BUCKET,
                                true,
                                false));
                        delegate = current;
                    }
                }
            }
            return current;
        }

        @Override
        public void store(String key, byte[] bytes) {
            delegate().store(key, bytes);
        }

        @Override
        public byte[] load(String key) {
            return delegate().load(key);
        }

        @Override
        public void delete(String key) {
            delegate().delete(key);
        }

        @Override
        public boolean exists(String key) {
            return delegate().exists(key);
        }
    }

    static String appUrl(String path) {
        return "http://localhost:" + APP_PORT + path;
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException("no free port for the API", e);
        }
    }

    // ---- the browser ---------------------------------------------------------------------------

    /**
     * A browser: keeps cookies (API session, CSRF) and follows redirects. Each one is a visitor with
     * its own IP: the test plays the reverse proxy (loopback, trusted) and sends it in
     * {@code X-Forwarded-For}, so the per-IP limits (GitHub #51) count each browser apart.
     */
    static final class Browser {

        private static final AtomicInteger NEXT_IP = new AtomicInteger();

        final LocalhostCookieJar cookies = new LocalhostCookieJar();

        /** What the proxy puts in {@code X-Forwarded-For}: the client's IP, last. */
        final String forwardedFor;

        Browser() {
            this(nextIp());
        }

        Browser(String forwardedFor) {
            this.forwardedFor = forwardedFor;
        }

        /** A new address in 198.18.0.0/15 (reserved for tests) for each browser of the run. */
        static String nextIp() {
            int n = NEXT_IP.getAndIncrement();
            return "198." + (18 + n / 65_536 % 2) + "." + (n / 256 % 256) + "." + (n % 256);
        }

        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        /** The staff code secrets enrolled in this run, by email: the API keeps them only sealed. */
        static final Map<String, byte[]> CODE_SECRETS = new ConcurrentHashMap<>();

        private static final ObjectMapper JSON = new ObjectMapper();

        /** The {@code user} of the last answer that opened a session ({@link #login}). */
        private Map<?, ?> sessionUser;

        /** The email of the last login through {@link #apiLogin}: whose mailbox holds the setup link. */
        private String loginEmail;

        /**
         * Logs in through our login endpoint (MLink-55), as a person does in React; the password answer is not
         * checked here. A practitioner or staff member then does the code step (MLink-62/63) as with their
         * authenticator app: enrols at the first login of the run, then sends the next code. A code step that
         * does not open the session fails the test.
         */
        Browser login(String email, String password) throws Exception {
            Map<?, ?> answer = json(apiLogin(email, password));
            if (!Boolean.TRUE.equals(answer.get("mfaRequired"))) {
                sessionUser = (Map<?, ?>) answer.get("user");
                return this;
            }
            String who = email.toLowerCase();
            if (Boolean.TRUE.equals(answer.get("mfaSetupRequired"))) {
                HttpResponse<String> setup = mfaSetup();
                if (setup.statusCode() != 200) {
                    throw new AssertionError("code setup for " + email + ": " + setup.statusCode() + " " + setup.body());
                }
                CODE_SECRETS.put(who, Totp.fromBase32((String) json(setup).get("secret")));
            }
            byte[] secret = CODE_SECRETS.get(who);
            if (secret == null) {
                throw new AssertionError(email + " has a code enrolled outside this run: no secret to compute it");
            }
            HttpResponse<String> verify = mfaVerify(CLOCK.nextCode(secret));
            if (verify.statusCode() != 200) {
                throw new AssertionError("code step for " + email + ": " + verify.statusCode() + " " + verify.body());
            }
            sessionUser = (Map<?, ?>) json(verify).get("user");
            return this;
        }

        /** The roles the API gave the session that {@link #login} opened, as React reads them. */
        List<String> sessionRoles() {
            return sessionUser == null ? List.of()
                    : ((List<?>) sessionUser.get("roles")).stream().map(String::valueOf).toList();
        }

        /**
         * Endpoint 8, as React does once the person opened the setup link mailed at this login (review of #97): the
         * token of the newest such mail to the address this browser logged in with.
         */
        HttpResponse<String> mfaSetup() throws Exception {
            return mfaSetup(new Mailbox().enrolmentToken(loginEmail));
        }

        /** Endpoint 8 with this token ({@code null}: no body), the pending code step being the session's. */
        HttpResponse<String> mfaSetup(String token) throws Exception {
            return post("/api/auth/mfa/setup", token == null ? "" : "{\"token\":\"" + token + "\"}", true);
        }

        /** Endpoint 9, as React does. */
        HttpResponse<String> mfaVerify(String code) throws Exception {
            return post("/api/auth/mfa/verify", "{\"code\":\"" + code + "\"}", true);
        }

        /** A JSON object body, or an empty map when there is none. */
        static Map<?, ?> json(HttpResponse<String> response) {
            String body = response.body();
            return body == null || !body.startsWith("{") ? Map.of() : JSON.readValue(body, Map.class);
        }

        /** Logs in through our login endpoint (MLink-55), as React does: CSRF cookie first, then the JSON post. */
        HttpResponse<String> apiLogin(String email, String password) throws Exception {
            loginEmail = email;
            call("/api/auth/csrf");
            return post("/api/auth/login", "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", true);
        }
        /** Logs out as React does: a POST with the CSRF header, no body. */
        HttpResponse<String> logout() throws Exception {
            return postJson("/api/auth/logout", "");
        }

        /** A write with an explicitly supplied session-generation header (queued-write replay tests). */
        HttpResponse<String> postWithContext(String path, String json, String context) throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(appUrl(path)))
                    .header("X-Forwarded-For", forwardedFor)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header(com.example.apimedlink.security.WriteContextFilter.HEADER, context)
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            String csrf = cookies.value("XSRF-TOKEN");
            if (csrf != null) {
                request.header("X-XSRF-TOKEN", csrf);
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        /** A JSON post; {@code withCsrf} echoes the XSRF-TOKEN cookie in the X-XSRF-TOKEN header. */
        HttpResponse<String> post(String path, String json, boolean withCsrf) throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(appUrl(path)))
                    .header("X-Forwarded-For", forwardedFor)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            String csrf = cookies.value("XSRF-TOKEN");
            if (withCsrf && csrf != null) {
                request.header("X-XSRF-TOKEN", csrf);
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        /**
         * A multipart upload as React does: CSRF header, a {@code title} part and a {@code file} part.
         *
         * <p>A null title omits the title part; a null filename omits the file part (missing-field cases).
         * An empty byte array still sends an empty file (empty-file case). The filename is escaped for the
         * quoted multipart header, so a test can prove the server sanitizes path separators and quotes.
         */
        HttpResponse<String> postMultipart(
                String path, String title, String filename, String contentType, byte[] bytes) throws Exception {
            if (cookies.value("XSRF-TOKEN") == null) {
                call("/api/auth/csrf");
            }
            String boundary = "----MedLinkBoundary" + UUID.randomUUID();
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            if (title != null) {
                body.writeBytes(("--" + boundary + "\r\n"
                                + "Content-Disposition: form-data; name=\"title\"\r\n"
                                + "Content-Type: text/plain; charset=UTF-8\r\n\r\n"
                                + title + "\r\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            if (filename != null) {
                body.writeBytes(("--" + boundary + "\r\n"
                                + "Content-Disposition: form-data; name=\"file\"; filename=\""
                                + quoted(filename) + "\"\r\n"
                                + "Content-Type: "
                                + (contentType == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : contentType)
                                + "\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                body.writeBytes(bytes == null ? new byte[0] : bytes);
                body.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            body.writeBytes(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(appUrl(path)))
                    .header("X-Forwarded-For", forwardedFor)
                    .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
            String csrf = cookies.value("XSRF-TOKEN");
            if (csrf != null) {
                request.header("X-XSRF-TOKEN", csrf);
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        /** The raw bytes of a response (documents are binary). */
        HttpResponse<byte[]> getBytes(String path) throws Exception {
            return http.send(get(appUrl(path)), HttpResponse.BodyHandlers.ofByteArray());
        }

        /** A DELETE from React, with the CSRF header. */
        HttpResponse<String> delete(String path) throws Exception {
            if (cookies.value("XSRF-TOKEN") == null) {
                call("/api/auth/csrf");
            }
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(appUrl(path)))
                    .header("X-Forwarded-For", forwardedFor)
                    .DELETE();
            String csrf = cookies.value("XSRF-TOKEN");
            if (csrf != null) {
                request.header("X-XSRF-TOKEN", csrf);
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        private static String quoted(String filename) {
            return filename.replace("\\", "\\\\").replace("\"", "\\\"");
        }

        HttpResponse<String> call(String path) throws Exception {
            return http.send(get(appUrl(path)), HttpResponse.BodyHandlers.ofString());
        }

        /** A write from React: fetches the CSRF cookie once, then posts with it. */
        HttpResponse<String> postJson(String path, String json) throws Exception {
            if (cookies.value("XSRF-TOKEN") == null) {
                call("/api/auth/csrf");
            }
            return post(path, json, true);
        }

        /** A PUT from React: fetches the CSRF cookie once, then sends the JSON body with it (US-15). */
        HttpResponse<String> putJson(String path, String json) throws Exception {
            if (cookies.value("XSRF-TOKEN") == null) {
                call("/api/auth/csrf");
            }
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(appUrl(path)))
                    .header("X-Forwarded-For", forwardedFor)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .PUT(HttpRequest.BodyPublishers.ofString(json));
            String csrf = cookies.value("XSRF-TOKEN");
            if (csrf != null) {
                request.header("X-XSRF-TOKEN", csrf);
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        private HttpRequest get(String url) {
            return HttpRequest.newBuilder(URI.create(url)).header("X-Forwarded-For", forwardedFor).GET().build();
        }
    }

    /**
     * Cookies for one host, by name. Java's CookieManager files cookies set by "localhost" under
     * "localhost.local" and never sends them back, which breaks Keycloak's login form. The API and
     * Keycloak both run on localhost here, so one jar by name is enough.
     */
    static final class LocalhostCookieJar extends CookieHandler {

        private final Map<String, String> cookies = new ConcurrentHashMap<>();

        /** The value of a cookie the browser holds, or null. */
        String value(String name) {
            return cookies.get(name);
        }

        /** Puts a cookie in the jar by hand, as if the server had set it (e.g. an old session id). */
        void set(String name, String value) {
            cookies.put(name, value);
        }

        @Override
        public Map<String, List<String>> get(URI uri, Map<String, List<String>> requestHeaders) {
            if (cookies.isEmpty()) {
                return Map.of();
            }
            String header = cookies.entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue())
                    .collect(Collectors.joining("; "));
            return Map.of("Cookie", List.of(header));
        }

        @Override
        public void put(URI uri, Map<String, List<String>> responseHeaders) {
            responseHeaders.forEach((name, values) -> {
                if (name != null && name.equalsIgnoreCase("Set-Cookie")) {
                    values.forEach(this::store);
                }
            });
        }

        private void store(String setCookie) {
            for (HttpCookie cookie : HttpCookie.parse(setCookie)) {
                if (cookie.getMaxAge() == 0) {
                    cookies.remove(cookie.getName());
                } else {
                    cookies.put(cookie.getName(), cookie.getValue());
                }
            }
        }
    }

    // ---- the Keycloak console ------------------------------------------------------------------

    /** What an admin does in the Keycloak console, through its admin REST API (master admin). */
    static final class KeycloakConsole {

        private final RestClient http = RestClient.builder().baseUrl(keycloakUrl()).build();

        private String token() {
            Map<?, ?> response = http.post()
                    .uri("/realms/master/protocol/openid-connect/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body("grant_type=password&client_id=admin-cli&username=admin&password=admin")
                    .retrieve()
                    .body(Map.class);
            return "Bearer " + response.get("access_token");
        }

        /** A patient created by hand in the console: enabled, email verified, permanent password. */
        UUID createUser(String email, String password) {
            return createUser(email, password, true);
        }

        /** Same, choosing whether the email is verified (an unverified one: a sign-up whose link was never opened). */
        UUID createUser(String email, String password, boolean emailVerified) {
            return createUser(email, password, emailVerified, List.of("/patients"));
        }

        /**
         * A practitioner ({@code /practitioners}) or staff member ({@code /administrative-staff}) made in the
         * console, in that group only: exactly what the admin does, nothing cleaned up after.
         */
        UUID createUser(String email, String password, String group) {
            return createUser(email, password, true, List.of(group));
        }

        /** An account an admin put in several groups by mistake (a person holds one role only). */
        UUID createUserInGroups(String email, String password, List<String> groups) {
            return createUser(email, password, true, groups);
        }

        /** The paths of the user's groups, as the console's Groups tab lists them. */
        List<String> groups(UUID user) {
            return ((List<?>) read("/users/{id}/groups", user)).stream()
                    .map(group -> (String) ((Map<?, ?>) group).get("path"))
                    .toList();
        }

        private UUID createUser(String email, String password, boolean emailVerified, List<String> groups) {
            URI location = http.post().uri("/admin/realms/medlink/users")
                    .header(HttpHeaders.AUTHORIZATION, token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "username", email, "email", email, "firstName", "Console", "lastName", "User",
                            "enabled", true, "emailVerified", emailVerified, "groups", groups,
                            "credentials", List.of(Map.of("type", "password", "value", password, "temporary", false))))
                    .retrieve()
                    .toBodilessEntity()
                    .getHeaders()
                    .getLocation();
            String path = location.getPath();
            return UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
        }

        void update(UUID id, Map<String, Object> fields) {
            http.put().uri("/admin/realms/medlink/users/{id}", id)
                    .header(HttpHeaders.AUTHORIZATION, token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(fields)
                    .retrieve()
                    .toBodilessEntity();
        }

        void disable(UUID id) {
            update(id, Map.of("enabled", false));
        }

        /** The console's "Sign out" on a user: ends all their Keycloak sessions. */
        void signOutEverywhere(UUID id) {
            http.post().uri("/admin/realms/medlink/users/{id}/logout", id)
                    .header(HttpHeaders.AUTHORIZATION, token())
                    .retrieve()
                    .toBodilessEntity();
        }

        /** A read in the admin API, as JSON (an object or a list). */
        Object read(String path, Object... uriVariables) {
            return http.get().uri("/admin/realms/medlink" + path, uriVariables)
                    .header(HttpHeaders.AUTHORIZATION, token())
                    .retrieve()
                    .body(Object.class);
        }

        /** The realm's settings, as the console shows them. */
        Map<?, ?> realm() {
            return (Map<?, ?>) read("");
        }

        /** The console's Events tab for one user and one type, newest first. */
        List<?> events(UUID user, String type) {
            return (List<?>) read("/events?user={user}&type={type}&max=50", user, type);
        }

        /** The user's open Keycloak sessions, as the console's Sessions tab lists them. */
        List<?> sessions(UUID user) {
            return (List<?>) read("/users/{id}/sessions", user);
        }

        /** Brute-force status of a user: {@code disabled} is true while locked out. */
        Map<?, ?> lockout(UUID user) {
            return (Map<?, ?>) read("/attack-detection/brute-force/users/{id}", user);
        }
    }

    /** The token endpoint, called server to server as the API's login will (password grant). */
    static HttpResponse<String> passwordGrant(String clientId, String secret, String username, String password)
            throws Exception {
        String body = "grant_type=password&client_id=" + enc(clientId) + "&client_secret=" + enc(secret)
                + "&username=" + enc(username) + "&password=" + enc(password) + "&scope=openid";
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                        URI.create(keycloakUrl() + "/realms/medlink/protocol/openid-connect/token"))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    // ---- the mailbox ---------------------------------------------------------------------------

    /** The mails the API sent, read through Mailpit's API. */
    static final class Mailbox {

        static final String VERIFICATION_SUBJECT = "Confirmez votre adresse e-mail MedLink";
        static final String ENROLMENT_SUBJECT = "Configurez votre code de connexion MedLink";

        private static final Pattern VERIFY_LINK = Pattern.compile("verifier-email[?]token=([A-Za-z0-9_-]+)");
        private static final Pattern ENROLMENT_LINK = Pattern.compile("configurer-code[?]token=([A-Za-z0-9_-]+)");

        private final RestClient http =
                RestClient.builder().baseUrl("http://localhost:" + MAILPIT.getMappedPort(8025)).build();

        /** Mails sent to exactly this address (Mailpit's search also matches longer addresses), newest first. */
        List<Map<?, ?>> to(String email) {
            Map<?, ?> found = http.get().uri("/api/v1/search?query={q}", "to:\"" + email + "\"")
                    .retrieve().body(Map.class);
            return ((List<?>) found.get("messages")).stream()
                    .<Map<?, ?>>map(m -> (Map<?, ?>) m)
                    .filter(m -> ((List<?>) m.get("To")).stream()
                            .anyMatch(to -> email.equalsIgnoreCase((String) ((Map<?, ?>) to).get("Address"))))
                    .toList();
        }

        List<Map<?, ?>> to(String email, String subject) {
            return to(email).stream().filter(m -> subject.equals(m.get("Subject"))).toList();
        }

        List<Map<?, ?>> await(String email, String subject) {
            long deadline = System.nanoTime() + java.time.Duration.ofSeconds(15).toNanos();
            do {
                List<Map<?, ?>> messages = to(email, subject);
                if (!messages.isEmpty()) {
                    return messages;
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted waiting for mail", interrupted);
                }
            } while (System.nanoTime() < deadline);
            throw new AssertionError("No mail with subject " + subject + " to " + email);
        }

        String text(Map<?, ?> mail) {
            return (String) http.get().uri("/api/v1/message/{id}", mail.get("ID")).retrieve().body(Map.class).get("Text");
        }

        /** The token in the newest verification mail to this address. */
        String verificationToken(String email) {
            return token(email, VERIFICATION_SUBJECT, VERIFY_LINK);
        }

        /** The token in the newest staff-code setup mail to this address (MLink-62, review of #97). */
        String enrolmentToken(String email) {
            return token(email, ENROLMENT_SUBJECT, ENROLMENT_LINK);
        }

        private String token(String email, String subject, Pattern linkPattern) {
            List<Map<?, ?>> mails = await(email, subject);
            Matcher link = linkPattern.matcher(text(mails.get(0)));
            if (!link.find()) {
                throw new AssertionError("no link in the mail \"" + subject + "\" to " + email);
            }
            return link.group(1);
        }
    }

    static String uniqueEmail(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    /**
     * MLink-123: a document download is an attachment with an RFC 5987 filename, so a browser saves it
     * under the original name and never renders it as a page.
     */
    static void assertAttachmentContentDisposition(HttpResponse<?> response, String filename) {
        String disposition = response.headers().firstValue("Content-Disposition")
                .orElseThrow(() -> new AssertionError("no Content-Disposition header"));
        assertThat(disposition).startsWith("attachment");
        assertThat(disposition).containsIgnoringCase("filename*=UTF-8''" + rfc5987(filename));
    }

    /** RFC 5987 percent-encoding (space is %20, not URLEncoder's +). */
    private static String rfc5987(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
