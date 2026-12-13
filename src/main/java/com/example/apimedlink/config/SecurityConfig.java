package com.example.apimedlink.config;

import com.example.apimedlink.repository.SessionRevocationStore;
import com.example.apimedlink.security.JsonAccessDeniedHandler;
import com.example.apimedlink.security.JsonAuthenticationEntryPoint;
import com.example.apimedlink.security.Roles;
import com.example.apimedlink.security.RouteWords;
import com.example.apimedlink.security.SessionValidityFilter;
import com.example.apimedlink.security.WriteContextFilter;
import com.example.apimedlink.service.AuditService;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * BFF security: Keycloak handles login and passwords, the backend keeps the tokens
 * server-side and the browser only gets a session cookie (+ CSRF cookie for the SPA).
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    CookieCsrfTokenRepository csrfTokens(@Value("${server.servlet.session.cookie.secure:false}") boolean secureCookies) {
        // Same cookie as csrf.spa() (readable by the SPA), plus SameSite and Secure like the session cookie (MLink-84);
        // when not forced Secure, it stays Secure on HTTPS requests (the repository's default)
        CookieCsrfTokenRepository csrfTokens = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfTokens.setCookieCustomizer(cookie -> {
            cookie.sameSite("Strict");
            if (secureCookies) {
                cookie.secure(true);
            }
        });
        return csrfTokens;
    }

    @Bean
    SecurityFilterChain filterChain(
            HttpSecurity http,
            OAuth2AuthorizedClientManager authorizedClients,
            JsonMapper json,
            AuditService audit,
            RouteWords routeWords,
            SessionRevocationStore revocations,
            CookieCsrfTokenRepository csrfTokens,
            @Value("${server.servlet.session.cookie.secure:false}") boolean secureCookies) throws Exception {
        var denied = new JsonAccessDeniedHandler(json, audit, routeWords);
        http
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfTokens))
                .addFilterBefore(new WriteContextFilter(denied, secureCookies), CsrfFilter.class)
                .authorizeHttpRequests(auth -> auth
                        // sendError (CSRF refused, 415...) forwards to /error: keep that status, not a 401
                        .dispatcherTypeMatchers(DispatcherType.ERROR)
                        .permitAll()
                        .requestMatchers(
                                "/actuator/health",
                                "/actuator/info",
                                "/v3/api-docs/**",
                                "/scalar",
                                "/scalar/**")
                        .permitAll()
                        // Staging/prod: Actuator exists only on the private management port, where Prometheus
                        // scrapes without a login; dev serves it on the main port (GitHub #49)
                        .requestMatchers(HttpMethod.GET, "/actuator/prometheus")
                        .permitAll()
                        // Probes on the main port: {"status":"UP"} only, for the deploy check and healthchecks
                        .requestMatchers(HttpMethod.GET, "/livez", "/readyz")
                        .permitAll()
                        // Public auth endpoints (plan.md §4); CSRF still applies to these POSTs
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf", "/api/auth/consent")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST,
                                "/api/auth/login",
                                "/api/auth/register",
                                "/api/auth/verify-email",
                                "/api/auth/verify-email/resend",
                                "/api/auth/account/activate",
                                "/api/auth/account/activate/resend",
                                "/api/auth/password",
                                // US-03: forgot my password, then the link from the mail
                                "/api/auth/password/forgot",
                                "/api/auth/password/reset",
                                // Staff code step: the pending step login started is the guard (MLink-62/63)
                                "/api/auth/mfa/setup",
                                "/api/auth/mfa/verify")
                        .permitAll()
                        // Patients only, checked before the body is read: a body Spring cannot parse would otherwise
                        // give a non-patient the 400 of the parsing, not 403 (review on #87). The method keeps its
                        // @PreAuthorize as well.
                        .requestMatchers(HttpMethod.GET, "/api/slots", "/api/slots/filters")
                        .hasRole(Roles.PATIENT)
                        .requestMatchers(HttpMethod.POST, "/api/appointments", "/api/appointments/**")
                        .hasRole(Roles.PATIENT)
                        // US-16: the patient's own export, patients only
                        .requestMatchers(HttpMethod.GET, "/api/patients/me/export")
                        .hasRole(Roles.PATIENT)
                        // The role before anything reads the request: Spring converts query dates and the JSON body before
                        // @PreAuthorize, so without this rule a patient would get 400, not 403 (MLink-26, review on #116)
                        .requestMatchers("/api/practitioner/**")
                        .hasRole(Roles.PRACTITIONER)
                        // US-15: own profile, patients only, decided before the body is read (as the rules above)
                        .requestMatchers("/api/patients/me/reassignments", "/api/patients/me/reassignments/**")
                        .hasRole(Roles.PATIENT)
                        .requestMatchers("/api/patients/me", "/api/patients/me/notification-preferences",
                                "/api/patients/me/email-change", "/api/patients/me/email-change/confirm")
                        .hasRole(Roles.PATIENT)
                        // The role before Spring reads the request, so a patient never gets a 400 (MLink-31, as #116)
                        .requestMatchers(HttpMethod.GET, "/api/patients/*/record")
                        .hasRole(Roles.PRACTITIONER)
                        // The reports too, before the body is read: a patient sending a bad body gets 403 (MLink-32)
                        .requestMatchers("/api/patients/*/reports")
                        .hasRole(Roles.PRACTITIONER)
                        // US-25 / US-13: results published by a practitioner, read by their patient
                        .requestMatchers("/api/patients/*/results")
                        .hasRole(Roles.PRACTITIONER)
                        .requestMatchers(HttpMethod.GET, "/api/results/me")
                        .hasRole(Roles.PATIENT)
                        // MLink-123/125: staff upload; staff or the owner patient list and download.
                        // The controller repeats the rule with @PreAuthorize, and the service checks ownership.
                        // US-25: an attached practitioner uploads and lists too (the service checks the link)
                        .requestMatchers(HttpMethod.POST, "/api/patients/*/documents")
                        .hasAnyRole(Roles.ADMINISTRATIVE_STAFF, Roles.PRACTITIONER)
                        .requestMatchers(HttpMethod.GET, "/api/patients/*/documents")
                        .hasAnyRole(Roles.PATIENT, Roles.ADMINISTRATIVE_STAFF, Roles.PRACTITIONER)
                        .requestMatchers(HttpMethod.GET, "/api/patients/*/documents/*")
                        .hasAnyRole(Roles.PATIENT, Roles.ADMINISTRATIVE_STAFF)
                        // US-16: the patient's own deletion request, patients only, before anything is read
                        .requestMatchers("/api/patients/me/deletion-request")
                        .hasRole(Roles.PATIENT)
                        // Staff only, decided before any body is read: a patient sending a bad body gets 403, not 400
                        .requestMatchers("/api/admin/**")
                        .hasRole(Roles.ADMINISTRATIVE_STAFF)
                        .anyRequest()
                        .authenticated())
                // Every logged-in call checks Keycloak still accepts the account (GitHub #28)
                .addFilterBefore(new SessionValidityFilter(authorizedClients, json, revocations), AuthorizationFilter.class)
                // Not logged in (no session, unknown, ended or expired): 401 with our JSON error, never a redirect
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(new JsonAuthenticationEntryPoint(json))
                        // Every refusal, before or inside a controller: 403 with our JSON error, audited (MLink-59)
                        .accessDeniedHandler(denied));
        return http.build();
    }
}
