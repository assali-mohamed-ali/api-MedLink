package com.example.apimedlink.service;

import java.util.Optional;
import java.util.UUID;

/**
 * The only door to Keycloak's admin API, through the {@code medlink-admin} service account.
 *
 * <p>Errors: {@link com.example.apimedlink.exception.EmailTakenException} (409),
 * {@link com.example.apimedlink.exception.InvalidPasswordException} (password policy),
 * {@link jakarta.persistence.EntityNotFoundException} (unknown user),
 * {@link com.example.apimedlink.exception.KeycloakUnavailableException} (anything else, or no answer).
 */
public interface KeycloakAdminService {

    /** Creates an enabled user with {@code emailVerified=false} in the given group; returns its Keycloak id. */
    UUID createUser(String username, String email, String firstName, String lastName, String groupPath);

    /** Creates a disabled, unverified patient under a unique, operation-owned username. */
    UUID createPendingPatient(String marker, String email, String firstName, String lastName);

    Optional<KeycloakUser> findUserByUsername(String username);

    /** Restores the ordinary username and enables the verified-owned identity, with readback. */
    void finishPatientProvisioning(UUID id, String marker, String email);

    /**
     * Sets a permanent (not temporary) password, checked against the realm's password policy.
     * Keycloak also removes UPDATE_PASSWORD in the same call and keeps any other required action.
     */
    void setPassword(UUID id, String password);

    void deleteUser(UUID id);

    void setEmailVerified(UUID id, boolean verified);

    KeycloakUser getUser(UUID id);

    /** Exact email lookup, used only after Keycloak accepted the password. */
    Optional<KeycloakUser> findByEmail(String email);

    /** Adds Keycloak's UPDATE_PASSWORD required action, keeping any other pending action. Idempotent. */
    void requirePasswordChange(UUID id);

    /** Ends every open Keycloak session of this user. Idempotent. */
    void endSessions(UUID id);

    /**
     * One page of users (page starts at 0). {@code search} is matched against email and names; empty means
     * everyone. Each entry carries the path of the group the user is in.
     */
    KeycloakUserPage searchUsers(String search, int page, int size);

    /** Whether removing this enabled, verified staff account would leave no other active staff account. */
    boolean isLastActiveStaff(UUID id);

    /** True only for an enabled, verified identity with exactly the practitioner group. */
    boolean isActivePractitioner(UUID id);

    /** Puts the user in the given group and takes them out of any other group. Idempotent. */
    void moveToGroup(UUID id, String groupPath);

    /** Enables or disables the account in Keycloak. A disabled user cannot log in. Idempotent. */
    void setEnabled(UUID id, boolean enabled);

    /** Changes both login and verified email after proof of ownership of the new mailbox. */
    void changeVerifiedEmail(UUID id, String email);

    /** Changes the displayed first and last name only. 404 when the account is unknown. */
    void updateUser(UUID id, String firstName, String lastName);
}
