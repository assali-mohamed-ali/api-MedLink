package com.example.apimedlink.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.OnCommittedResponseWrapper;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

/** Binds a browser write to the session generation observed when the action was initiated. */
public final class WriteContextFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-MedLink-Write-Context";
    public static final String CONTRACT_HEADER = "X-MedLink-Write-Context-Contract";
    public static final String CONTRACT_VERSION = "1";
    private static final String COOKIE = "MEDLINK-WRITE-CONTEXT";
    private static final String MATCHED = WriteContextFilter.class.getName() + ".matched";
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private final JsonAccessDeniedHandler denied;
    private final boolean secureCookies;

    public WriteContextFilter(JsonAccessDeniedHandler denied, boolean secureCookies) {
        this.denied = denied;
        this.secureCookies = secureCookies;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getServletPath().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(CONTRACT_HEADER, CONTRACT_VERSION);
        var previous = WebUtils.getCookie(request, COOKIE);
        var wrapped = new OnCommittedResponseWrapper(response) {
            @Override
            protected void onResponseCommitted() {
                publish();
            }

            void publish() {
                if (isDisableOnResponseCommitted()) {
                    return;
                }
                disableOnResponseCommitted();
                String current = generation(request);
                if (previous == null || !current.equals(previous.getValue())) {
                    addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, current)
                            .path("/").sameSite("Strict").secure(secureCookies || request.isSecure())
                            .build().toString());
                }
            }
        };
        String supplied = request.getHeader(HEADER);
        try {
            if (supplied != null && !SAFE.contains(request.getMethod())) {
                // Resolve Spring's deferred authentication before comparing the session generation.
                SecurityContextHolder.getContext().getAuthentication();
                if (!generation(request).equals(supplied)) {
                    denied.handle(request, wrapped, new ContextChanged());
                    return;
                }
                request.setAttribute(MATCHED, Boolean.TRUE);
            }
            chain.doFilter(request, wrapped);
        } finally {
            if (!wrapped.isCommitted()) {
                wrapped.publish();
            }
        }
    }

    static boolean matched(HttpServletRequest request) {
        return Boolean.TRUE.equals(request.getAttribute(MATCHED));
    }

    private static String generation(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) {
            return "anonymous";
        }
        try {
            // This marker is not a session credential. It changes on servlet session ID rotation.
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] value = digest.digest(("medlink-write-context:" + session.getId()).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static final class ContextChanged extends AccessDeniedException {
        ContextChanged() {
            super("Authentication context changed");
        }
    }
}
