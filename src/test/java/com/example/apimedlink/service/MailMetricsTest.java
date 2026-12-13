package com.example.apimedlink.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

class MailMetricsTest {

    @Test
    void countsSmtpOutcomesAndPreservesTheDeliveryError() {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MailService mail = new MailService(sender, registry, "sender@example.invalid", "https://example.invalid");
        mail.sendSignupAttemptOnExistingAccount("recipient@example.invalid");

        MailSendException failure = new MailSendException("Synthetic relay failure");
        doThrow(failure).when(sender).send(any(MimeMessage.class));
        assertThatThrownBy(() -> mail.sendSignupAttemptOnExistingAccount("recipient@example.invalid"))
                .isSameAs(failure);
        assertThat(registry.get("medlink.mail.smtp").tag("outcome", "accepted").counter().count()).isEqualTo(1);
        assertThat(registry.get("medlink.mail.smtp").tag("outcome", "failed").counter().count()).isEqualTo(1);
    }
}
