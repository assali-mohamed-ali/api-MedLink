package com.example.apimedlink.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.example.apimedlink.dto.RegisterRequest;
import com.example.apimedlink.exception.ApiException;
import com.example.apimedlink.service.EmailVerificationService;
import com.example.apimedlink.service.RegistrationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class RegistrationMetricsTest {
    @Test
    void deliberateClosureAndUnexpectedFailureHaveDistinctOutcomes() {
        RegistrationService registration = mock(RegistrationService.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuthBffController controller = new AuthBffController(registration, mock(EmailVerificationService.class), registry);
        RegisterRequest request = new RegisterRequest("person@example.invalid", "synthetic", "Synthetic", "Person",
                LocalDate.of(1990, 1, 1), null, null, null);
        controller.register(request);

        ApiException closure = new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CONSENT_UNAVAILABLE", "Closure");
        doThrow(closure).doThrow(new IllegalStateException("Infrastructure")).when(registration).register(any(), any(), any());
        assertThatThrownBy(() -> controller.register(request)).isSameAs(closure);
        assertThatThrownBy(() -> controller.register(request)).isInstanceOf(IllegalStateException.class);

        assertThat(registry.get("medlink.registration").tag("outcome", "accepted").counter().count()).isEqualTo(1);
        assertThat(registry.get("medlink.registration").tag("outcome", "closed").counter().count()).isEqualTo(1);
        assertThat(registry.get("medlink.registration").tag("outcome", "infrastructure_error").counter().count()).isEqualTo(1);
    }
}
