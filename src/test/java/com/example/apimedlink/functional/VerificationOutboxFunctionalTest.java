package com.example.apimedlink.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import com.example.apimedlink.TestcontainersConfiguration;
import com.example.apimedlink.model.EmailToken.Purpose;
import com.example.apimedlink.model.Patient;
import com.example.apimedlink.repository.UserRepository;
import com.example.apimedlink.service.ConsentPolicy;
import com.example.apimedlink.service.EmailTokenService;
import com.example.apimedlink.service.EmailVerificationService;
import com.example.apimedlink.service.RegistrationService;
import com.example.apimedlink.service.VerificationEmailOutbox;
import jakarta.mail.internet.MimeMessage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(properties = {"app.mail.verification-outbox-interval-ms=3600000",
        "spring.datasource.hikari.maximum-pool-size=2"})
@Import(TestcontainersConfiguration.class)
class VerificationOutboxFunctionalTest {

    @DynamicPropertySource
    static void servicePorts(DynamicPropertyRegistry registry) {
        FunctionalTestBase.appProperties(registry);
    }

    @Autowired
    RegistrationService registrations;

    @Autowired
    EmailVerificationService verification;

    @Autowired
    VerificationEmailOutbox outbox;

    @Autowired
    EmailTokenService tokens;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate db;

    @Autowired
    MeterRegistry metrics;

    @MockitoSpyBean
    JavaMailSender smtp;

    @Test
    void registrationCommitsAnEncryptedMessageAndRetriesAfterSmtpRecovers() throws Exception {
        String email = "smtp-recovery-" + UUID.randomUUID() + "@example.com";
        var mailbox = new FunctionalTestBase.Mailbox();

        JavaMailSenderImpl unavailableRelay = new JavaMailSenderImpl();
        unavailableRelay.setHost(FunctionalTestBase.MAILPIT.getHost());
        // Target the disposable container's HTTP port to force a real network-level SMTP timeout.
        unavailableRelay.setPort(FunctionalTestBase.MAILPIT.getMappedPort(8025));
        unavailableRelay.getJavaMailProperties().setProperty("mail.smtp.timeout", "300");
        unavailableRelay.getJavaMailProperties().setProperty("mail.smtp.connectiontimeout", "300");
        doAnswer(invocation -> {
            unavailableRelay.send(invocation.getArgument(0, MimeMessage.class));
            return null;
        }).doCallRealMethod().when(smtp).send(any(MimeMessage.class));
        UUID id = register(email);
        assertThat(db.queryForObject("""
                SELECT status FROM verification_email_outbox WHERE user_id = ?
                """, String.class, id)).isEqualTo("PENDING");
        assertThat(db.queryForObject("""
                SELECT sealed_payload FROM verification_email_outbox WHERE user_id = ?
                """, byte[].class, id)).isNotEmpty();
        outbox.runDue(Instant.now());
        assertThat(db.queryForObject("select attempts from verification_email_outbox where user_id = ?",
                Integer.class, id)).isEqualTo(1);
        assertThat(mailbox.to(email)).isEmpty();

        outbox.runDue(Instant.now().plusSeconds(120));
        verification.verify(mailbox.verificationToken(email));
        assertThat(db.queryForObject("""
                SELECT status FROM verification_email_outbox WHERE user_id = ? AND sealed_payload IS NULL
                """, String.class, id)).isEqualTo("ACCEPTED");
        outbox.runDue(Instant.now().plusSeconds(240));
        assertThat(mailbox.to(email, FunctionalTestBase.Mailbox.VERIFICATION_SUBJECT)).hasSize(1);
    }

    @Test
    void aCancelledLinkIsRetiredWithoutRollingBackTheWorkerOrSendingAnObsoleteMessage() throws Exception {
        String email = "smtp-obsolete-" + UUID.randomUUID() + "@example.com";
        doThrow(new MailSendException("synthetic temporary SMTP failure")).doCallRealMethod()
                .when(smtp).send(any(MimeMessage.class));
        UUID id = register(email);
        tokens.cancelUnused(id, Purpose.VERIFY_EMAIL);

        outbox.runDue(Instant.now().plusSeconds(120));

        assertThat(db.queryForObject("""
                SELECT status FROM verification_email_outbox WHERE user_id = ? AND sealed_payload IS NULL
                """, String.class, id)).isEqualTo("EXPIRED");
        assertThat(new FunctionalTestBase.Mailbox().to(email)).isEmpty();
    }

    @Test
    void aRelayThatKeepsFailingReachesATerminalStateWithoutRetainingThePayload() throws Exception {
        String email = "smtp-terminal-" + UUID.randomUUID() + "@example.com";
        doThrow(new MailSendException("synthetic permanent relay failure"))
                .when(smtp).send(any(MimeMessage.class));
        UUID id = register(email);
        Instant now = Instant.now();
        for (int attempt = 1; attempt <= 8; attempt++) {
            outbox.runDue(now.plusSeconds(7200L * attempt));
        }

        assertThat(db.queryForObject("""
                SELECT status FROM verification_email_outbox WHERE user_id = ? AND sealed_payload IS NULL
                """, String.class, id)).isEqualTo("FAILED");
        assertThat(db.queryForObject("SELECT attempts FROM verification_email_outbox WHERE user_id = ?",
                Integer.class, id)).isEqualTo(7);
        assertThat(metrics.get("medlink.mail.verification.outbox").tag("outcome", "FAILED").counter().count())
                .isGreaterThanOrEqualTo(1);
    }

    @Test
    void aSlowRelayDoesNotMakeConcurrentRegistrationsWaitForDelivery() throws Exception {
        String first = FunctionalTestBase.uniqueEmail("smtp-slow");
        var delivering = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            delivering.countDown();
            if (!release.await(45, TimeUnit.SECONDS)) {
                throw new MailSendException("synthetic relay wait elapsed");
            }
            return null;
        }).doCallRealMethod().when(smtp).send(any(MimeMessage.class));
        register(first);

        var pool = Executors.newFixedThreadPool(3);
        try {
            var worker = pool.submit(() -> outbox.runDue(Instant.now()));
            try {
                assertThat(delivering.await(10, TimeUnit.SECONDS)).isTrue();
                var one = pool.submit(() -> register(FunctionalTestBase.uniqueEmail("smtp-concurrent")));
                var two = pool.submit(() -> register(FunctionalTestBase.uniqueEmail("smtp-concurrent")));
                assertThat(one.get(20, TimeUnit.SECONDS)).isNotEqualTo(two.get(20, TimeUnit.SECONDS));
                assertThat(worker.isDone()).isFalse();
            } finally {
                release.countDown();
            }
            worker.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private UUID register(String email) {
        var profile = new Patient("Synthetic", "Patient", LocalDate.of(1990, 4, 12), null, null);
        profile.setConsentVersion(ConsentPolicy.CURRENT_VERSION);
        profile.setConsentedAt(Instant.now());
        registrations.register(email, SignupFunctionalTest.PASSWORD, profile);
        return users.findByEmail(email).orElseThrow().getId();
    }
}
