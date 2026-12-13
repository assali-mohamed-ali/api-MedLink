package com.example.apimedlink.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.apimedlink.model.EmailToken.Purpose;
import com.example.apimedlink.model.User;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * The staff code's first-setup link (MLink-62, review of #97): the branches a functional test cannot reach on
 * demand, token rotation and throttling before delivery.
 */
class MfaEnrolmentLinksTest {

    final EmailTokenService tokens = mock(EmailTokenService.class);
    final VerificationEmailOutbox outbox = mock(VerificationEmailOutbox.class);
    final MailThrottle throttle = mock(MailThrottle.class);
    final MfaEnrolmentLinks links = new MfaEnrolmentLinks(tokens, outbox, throttle);

    final UUID id = UUID.randomUUID();
    final User user = User.builder().id(id).username("staff@example.com").email("staff@example.com").build();

    @Test
    void aSendClosesOlderLinksThenMailsANewOne() {
        when(throttle.allow(MfaEnrolmentLinks.MAIL_KIND, "staff@example.com")).thenReturn(true);
        when(tokens.issue(id, Purpose.MFA_ENROLMENT)).thenReturn("the-token");

        links.send(user, "Amel");

        InOrder order = inOrder(tokens, outbox);
        order.verify(tokens).cancelUnused(id, Purpose.MFA_ENROLMENT);
        order.verify(tokens).issue(id, Purpose.MFA_ENROLMENT);
        order.verify(outbox).enqueue(id, Purpose.MFA_ENROLMENT, "staff@example.com", "Amel", "the-token");
    }

    @Test
    void aThrottledAddressGetsNothingAndItsLinkKeepsWorking() {
        when(throttle.allow(MfaEnrolmentLinks.MAIL_KIND, "staff@example.com")).thenReturn(false);

        links.send(user, "Amel");

        verify(tokens, never()).cancelUnused(any(), any());
        verify(tokens, never()).issue(any(), any());
        verify(outbox, never()).enqueue(any(), any(), any(), any(), any());
    }

}
