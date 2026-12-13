package com.example.apimedlink.service;

import com.example.apimedlink.config.KeycloakProperties;
import com.example.apimedlink.exception.EmailTakenException;
import com.example.apimedlink.exception.InvalidPasswordException;
import com.example.apimedlink.exception.KeycloakUnavailableException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.EntityNotFoundException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Keycloak admin REST API as the {@code medlink-admin} service account (client credentials).
 * The token is cached until 30 s before it expires; a 401 drops it and retries the call once.
 * Never logs a password or a token.
 */
@Service
public class RestKeycloakAdminService implements KeycloakAdminService {

    private static final Logger log = LoggerFactory.getLogger(RestKeycloakAdminService.class);
    private static final Duration EXPIRY_MARGIN = Duration.ofSeconds(30);

    private final RestClient http;
    private final KeycloakProperties keycloak;
    private final String users;
    private final String groupByPath;

    private String token;
    private Instant tokenValidUntil = Instant.MIN;

    public RestKeycloakAdminService(RestClient keycloakRestClient, KeycloakProperties keycloak) {
        this.http = keycloakRestClient;
        this.keycloak = keycloak;
        this.users = "/admin/realms/" + keycloak.realm() + "/users";
        this.groupByPath = "/admin/realms/" + keycloak.realm() + "/group-by-path/";
    }

    @Override
    public UUID createUser(String username, String email, String firstName, String lastName, String groupPath) {
        return createUser(new UserRepresentation(
                null, username, email, firstName, lastName, true, false, List.of(groupPath)));
    }

    @Override
    public UUID createPendingPatient(String marker, String email, String firstName, String lastName) {
        UUID id = createUser(new UserRepresentation(null, marker, email, firstName, lastName,
                false, false, List.of(RegistrationService.PATIENTS_GROUP)));
        if (!pendingPatientMatches(getUserRepresentation(id), marker, email)) {
            throw new KeycloakUnavailableException("create pending patient: ownership readback failed");
        }
        return id;
    }

    private UUID createUser(UserRepresentation body) {
        URI location = call("create user", bearer -> http.post().uri(users)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((request, response) -> {
                    if (response.getStatusCode().value() == 409) {
                        throw new EmailTakenException();
                    }
                    expectSuccess(response.getStatusCode(), "create user");
                    return response.getHeaders().getLocation();
                }));
        if (location == null) {
            throw new KeycloakUnavailableException("create user: no Location header");
        }
        String path = location.getPath();
        try {
            return UUID.fromString(path == null ? "" : path.substring(path.lastIndexOf('/') + 1));
        } catch (IllegalArgumentException malformed) {
            throw new KeycloakUnavailableException("create user: invalid Location header");
        }
    }

    @Override
    public void setPassword(UUID id, String password) {
        CredentialRepresentation body = new CredentialRepresentation("password", password, false);
        call("set password", bearer -> http.put().uri(users + "/{id}/reset-password", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((request, response) -> {
                    if (response.getStatusCode().value() == 400) {
                        ErrorRepresentation error = response.bodyTo(ErrorRepresentation.class);
                        throw new InvalidPasswordException(
                                error == null ? null : error.error(), error == null ? null : error.description());
                    }
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "set password");
                    return null;
                }));
    }

    @Override
    public void deleteUser(UUID id) {
        call("delete user", bearer -> http.delete().uri(users + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "delete user");
                    return null;
                }));
    }

    @Override
    public void setEmailVerified(UUID id, boolean verified) {
        UserRepresentation body = new UserRepresentation(null, null, null, null, null, null, verified, null);
        call("set email verified", bearer -> http.put().uri(users + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "set email verified");
                    return null;
                }));
    }
        @Override
    public void setEnabled(UUID id, boolean enabled) {
        UserRepresentation body = new UserRepresentation(null, null, null, null, null, enabled, null, null);
        call("set enabled", bearer -> http.put().uri(users + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "set enabled");
                    return null;
                }));
    }

    @Override
    public void changeVerifiedEmail(UUID id, String email) {
        UserRepresentation body = new UserRepresentation(null, email, email, null, null, null, true, null);
        call("change verified email", bearer -> http.put().uri(users + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((request, response) -> {
                    if (response.getStatusCode().value() == 409) {
                        throw new EmailTakenException();
                    }
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "change verified email");
                    return null;
                }));
        // A 204 alone is insufficient: an identity profile can ignore a read-only attribute.
        UserRepresentation updated = getUserRepresentation(id);
        if (!email.equalsIgnoreCase(updated.email()) || !email.equalsIgnoreCase(updated.username())
                || !Boolean.TRUE.equals(updated.emailVerified())) {
            throw new KeycloakUnavailableException("change verified email: identity readback mismatch");
        }
    }

    @Override
    public void updateUser(UUID id, String firstName, String lastName) {
        UserRepresentation body = new UserRepresentation(null, null, null, firstName, lastName, null, null, null);
        call("update user", bearer -> http.put().uri(users + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "update user");
                    return null;
                }));
    }

    @Override
    public KeycloakUser getUser(UUID id) {
        return toUser(id, getUserRepresentation(id));
    }

    private UserRepresentation getUserRepresentation(UUID id) {
        UserRepresentation user = call("get user", bearer -> http.get().uri(users + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "get user");
                    return response.bodyTo(UserRepresentation.class);
                }));
        if (user == null) {
            throw new KeycloakUnavailableException("get user: empty body");
        }
        return user;
    }

    @Override
    public Optional<KeycloakUser> findByEmail(String email) {
        UserRepresentation[] found = call("find user by email", bearer -> http.get()
                .uri(users + "?email={email}&exact=true&briefRepresentation=false", email)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(UserRepresentation[].class));
        return found == null || found.length == 0
                ? Optional.empty()
                : Optional.of(toUser(UUID.fromString(found[0].id()), found[0]));
    }

    @Override
    public Optional<KeycloakUser> findUserByUsername(String username) {
        UserRepresentation[] found = call("find user by username", bearer -> http.get()
                .uri(users + "?username={username}&exact=true&briefRepresentation=false", username)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(UserRepresentation[].class));
        if (found == null) {
            throw new KeycloakUnavailableException("find user by username: empty body");
        }
        return java.util.Arrays.stream(found)
                .filter(user -> username.equals(user.username()))
                .map(user -> toUser(UUID.fromString(user.id()), user)).findFirst();
    }

    @Override
    public void finishPatientProvisioning(UUID id, String marker, String email) {
        UserRepresentation current = getUserRepresentation(id);
        // A retry after an ambiguous PUT must not undo a later staff disable or email verification.
        if (email.equals(current.username()) && email.equals(current.email())) {
            return;
        }
        if (!pendingPatientMatches(current, marker, email)) {
            throw new KeycloakUnavailableException("finish patient provisioning: ownership readback failed");
        }
        UserRepresentation update = new UserRepresentation(null, email, null, null, null, true, null, null);
        call("finish patient provisioning", bearer -> http.put().uri(users + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(update)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "finish patient provisioning");
                    return null;
                }));
        UserRepresentation applied = getUserRepresentation(id);
        if (!email.equals(applied.username()) || !email.equals(applied.email())) {
            throw new KeycloakUnavailableException("finish patient provisioning: update not observed");
        }
    }

    private static boolean pendingPatientMatches(UserRepresentation user, String marker, String email) {
        return marker.equals(user.username()) && email.equals(user.email())
                && Boolean.FALSE.equals(user.enabled()) && Boolean.FALSE.equals(user.emailVerified());
    }

    @Override
    public void requirePasswordChange(UUID id) {
        KeycloakUser user = getUser(id);
        List<String> actions = new ArrayList<>(user.requiredActions());
        if (!actions.contains("UPDATE_PASSWORD")) {
            actions.add("UPDATE_PASSWORD");
        }
        updateRequiredActions(id, actions);
    }

    @Override
    public void endSessions(UUID id) {
        call("end user sessions", bearer -> http.post().uri(users + "/{id}/logout", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "end user sessions");
                    return null;
                }));
    }

    @Override
    public KeycloakUserPage searchUsers(String search, int page, int size) {
        // Only characters that cannot add a parameter to the Keycloak URL
        String text = search == null ? "" : search.trim().replaceAll("[^\\p{L}\\p{N} @._-]", "");
        String filter = text.isEmpty() ? "" : "search={search}&";
        Map<String, Object> vars = Map.of("search", text, "first", (long) page * size, "max", size);
        Long total = call("count users", bearer -> http.get()
                .uri(users + "/count" + (text.isEmpty() ? "" : "?search={search}"), vars)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> {
                    expectSuccess(response.getStatusCode(), "count users");
                    return response.bodyTo(Long.class);
                }));
        UserRepresentation[] found = call("search users", bearer -> http.get()
                .uri(users + "?" + filter + "first={first}&max={max}&briefRepresentation=false", vars)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> {
                    expectSuccess(response.getStatusCode(), "search users");
                    return response.bodyTo(UserRepresentation[].class);
                }));
        List<KeycloakUserPage.Entry> items = new ArrayList<>();
        if (found != null) {
            for (UserRepresentation user : found) {
                UUID id = UUID.fromString(user.id());
                List<String> groupPaths = groupsOf(id).stream().map(GroupRepresentation::path).toList();
                items.add(new KeycloakUserPage.Entry(toUser(id, user), groupPaths));
            }
        }
        return new KeycloakUserPage(items, total == null ? 0 : total);
    }

    @Override
    public boolean isActivePractitioner(UUID id) {
        try {
            KeycloakUser account = getUser(id);
            return account.enabled() && account.emailVerified()
                    && groupsOf(id).stream().map(GroupRepresentation::path).toList()
                            .equals(List.of(RoleGroups.pathOf(com.example.apimedlink.security.Roles.PRACTITIONER)));
        } catch (jakarta.persistence.EntityNotFoundException missing) {
            return false;
        }
    }

    @Override
    public boolean isLastActiveStaff(UUID id) {
        String staffPath = RoleGroups.pathOf(com.example.apimedlink.security.Roles.ADMINISTRATIVE_STAFF);
        if (groupsOf(id).stream().noneMatch(group -> staffPath.equals(group.path()))) {
            return false;
        }
        KeycloakUser target = getUser(id);
        if (!target.enabled() || !target.emailVerified()) {
            return false;
        }
        String group = groupId(staffPath);
        String members = "/admin/realms/" + keycloak.realm() + "/groups/{group}/members?first={first}&max=100";
        for (int first = 0; ; first += 100) {
            int offset = first;
            UserRepresentation[] page = call("list staff members", bearer -> http.get()
                    .uri(members, group, offset)
                    .header(HttpHeaders.AUTHORIZATION, bearer)
                    .accept(MediaType.APPLICATION_JSON)
                    .exchange((request, response) -> {
                        expectSuccess(response.getStatusCode(), "list staff members");
                        return response.bodyTo(UserRepresentation[].class);
                    }));
            if (page == null) {
                throw new KeycloakUnavailableException("list staff members: missing response");
            }
            for (UserRepresentation member : page) {
                UUID other = UUID.fromString(member.id());
                if (!id.equals(other) && Boolean.TRUE.equals(member.enabled())
                        && Boolean.TRUE.equals(member.emailVerified())
                        && groupsOf(other).stream().map(GroupRepresentation::path).toList().equals(List.of(staffPath))) {
                    return false;
                }
            }
            if (page.length < 100) {
                return true;
            }
        }
    }

    @Override
    public void moveToGroup(UUID id, String groupPath) {
        String target = groupId(groupPath);
        List<GroupRepresentation> current = groupsOf(id); // 404 here when the user does not exist
        if (current.stream().noneMatch(group -> target.equals(group.id()))) {
            addToGroup(id, target);
        }
        // Added first: a failure in between leaves two roles (login refuses it), never none
        for (GroupRepresentation group : current) {
            if (!target.equals(group.id())) {
                removeFromGroup(id, group.id());
            }
        }
    }

    private List<GroupRepresentation> groupsOf(UUID id) {
        GroupRepresentation[] groups = call("get user groups", bearer -> http.get().uri(users + "/{id}/groups", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "get user groups");
                    return response.bodyTo(GroupRepresentation[].class);
                }));
        return groups == null ? List.of() : List.of(groups);
    }

    private String groupId(String groupPath) {
        String path = groupPath.startsWith("/") ? groupPath.substring(1) : groupPath;
        GroupRepresentation group = call("get group", bearer -> http.get().uri(groupByPath + "{path}", path)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .accept(MediaType.APPLICATION_JSON)
                .exchange((request, response) -> {
                    expectSuccess(response.getStatusCode(), "get group");
                    return response.bodyTo(GroupRepresentation.class);
                }));
        if (group == null || group.id() == null) {
            throw new KeycloakUnavailableException("get group: " + groupPath + " not found");
        }
        return group.id();
    }

    private void addToGroup(UUID id, String groupId) {
        call("add to group", bearer -> http.put().uri(users + "/{id}/groups/{groupId}", id, groupId)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "add to group");
                    return null;
                }));
    }

    private void removeFromGroup(UUID id, String groupId) {
        call("remove from group", bearer -> http.delete().uri(users + "/{id}/groups/{groupId}", id, groupId)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "remove from group");
                    return null;
                }));
    }

    private static KeycloakUser toUser(UUID id, UserRepresentation user) {
        List<String> actions = user.requiredActions() == null ? List.of() : user.requiredActions();
        return new KeycloakUser(id, user.email(), user.firstName(), user.lastName(),
                Boolean.TRUE.equals(user.enabled()), Boolean.TRUE.equals(user.emailVerified()), actions);
    }

    private void updateRequiredActions(UUID id, List<String> actions) {
        RequiredActionsRepresentation body = new RequiredActionsRepresentation(actions);
        call("update required actions", bearer -> http.put().uri(users + "/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange((request, response) -> {
                    expectFound(response.getStatusCode(), id);
                    expectSuccess(response.getStatusCode(), "update required actions");
                    return null;
                }));
    }

    /** Runs an admin call with the cached token; on a 401 gets a new token and tries once more. */
    private <T> T call(String what, Function<String, T> request) {
        try {
            try {
                return request.apply("Bearer " + token());
            } catch (TokenRefused e) {
                dropToken();
                return request.apply("Bearer " + token());
            }
        } catch (TokenRefused e) {
            throw new KeycloakUnavailableException(what + ": token refused twice");
        } catch (RestClientException e) {
            log.warn("Keycloak {} failed: {}", what, e.getClass().getSimpleName());
            throw new KeycloakUnavailableException(what + ": " + e.getClass().getSimpleName());
        }
    }

    private static void expectFound(HttpStatusCode status, UUID id) {
        if (status.value() == 404) {
            throw new EntityNotFoundException("Keycloak user " + id + " not found");
        }
    }

    private static void expectSuccess(HttpStatusCode status, String what) {
        if (status.value() == 401) {
            throw new TokenRefused();
        }
        if (!status.is2xxSuccessful()) {
            log.warn("Keycloak {} answered {}", what, status.value());
            throw new KeycloakUnavailableException(what + ": HTTP " + status.value());
        }
    }

    private synchronized String token() {
        if (token != null && Instant.now().isBefore(tokenValidUntil)) {
            return token;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", keycloak.admin().clientId());
        form.add("client_secret", keycloak.admin().clientSecret());
        TokenResponse response = http.post()
                .uri("/realms/{realm}/protocol/openid-connect/token", keycloak.realm())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .exchange((request, res) -> {
                    if (!res.getStatusCode().is2xxSuccessful()) {
                        log.warn("Keycloak refused the medlink-admin token: HTTP {}", res.getStatusCode().value());
                        throw new KeycloakUnavailableException("token: HTTP " + res.getStatusCode().value());
                    }
                    return res.bodyTo(TokenResponse.class);
                });
        if (response == null || response.accessToken() == null) {
            throw new KeycloakUnavailableException("token: empty answer");
        }
        token = response.accessToken();
        tokenValidUntil = Instant.now().plusSeconds(response.expiresIn()).minus(EXPIRY_MARGIN);
        return token;
    }

    private synchronized void dropToken() {
        token = null;
        tokenValidUntil = Instant.MIN;
    }

    /** The admin API refused our token (expired or revoked early). */
    private static final class TokenRefused extends RuntimeException {
        TokenRefused() {
            super(null, null, false, false);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record UserRepresentation(
            String id, String username, String email, String firstName, String lastName,
            Boolean enabled, Boolean emailVerified, List<String> groups, List<String> requiredActions) {

        UserRepresentation(String id, String username, String email, String firstName, String lastName,
                           Boolean enabled, Boolean emailVerified, List<String> groups) {
            this(id, username, email, firstName, lastName, enabled, emailVerified, groups, null);
        }
    }

    record CredentialRepresentation(String type, String value, boolean temporary) {}

    record RequiredActionsRepresentation(List<String> requiredActions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorRepresentation(String error, @JsonProperty("error_description") String description) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TokenResponse(@JsonProperty("access_token") String accessToken, @JsonProperty("expires_in") long expiresIn) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record GroupRepresentation(String id, String path) {}
}
