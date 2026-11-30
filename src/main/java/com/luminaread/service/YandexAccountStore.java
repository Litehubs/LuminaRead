package com.luminaread.service;

import com.luminaread.service.YandexAuthService.Profile;
import com.luminaread.service.YandexAuthService.Remember;
import com.luminaread.service.YandexProfileStore.Credential;

import java.io.IOException;
import java.time.Instant;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.luminaread.service.YandexAuthException.Reason.*;

/** Coordinates the profile file and secure vault. State changes run on the auth executor. */
final class YandexAccountStore {
    private static final Logger LOG = Logger.getLogger(YandexAccountStore.class.getName());
    private final Supplier<YandexProfileStore> profiles;
    private final Supplier<YandexSessions> sessions;
    private enum CredentialState { UNKNOWN, NONE, PRESENT }

    private CredentialState credential = CredentialState.UNKNOWN;

    YandexAccountStore(Supplier<YandexProfileStore> profiles, Supplier<YandexSessions> sessions) {
        this.profiles = profiles;
        this.sessions = sessions;
    }

    YandexProfileStore.SavedProfile load() throws YandexAuthException {
        try {
            var saved = profiles.get().load();
            if (saved != null) {
                credential = saved.credential() == Credential.NONE ? CredentialState.NONE : CredentialState.PRESENT;
            }
            return saved;
        } catch (IOException | RuntimeException ex) {
            throw new YandexAuthException(STORE_READ, ex);
        }
    }

    /** Read-only vault access can run alongside the auth executor. */
    YandexSessions.Saved readSession(String clientId) throws IOException {
        return sessions.get().load(clientId);
    }

    Remember remember(String clientId, YandexOAuth.Session session) throws IOException {
        deleteCredential();
        Profile profile = session.profile();
        YandexProfileStore store;
        try {
            store = profiles.get();
            store.save(profile, Credential.NONE);
        } catch (IOException | RuntimeException ex) {
            throw new YandexAuthException(STORE_SAVE, ex);
        }
        try {
            var vault = sessions.get();
            if (!vault.available() || !session.expiresAt().isAfter(Instant.now())) return Remember.PROFILE;
            // Record that cleanup is needed before writing to the other store.
            store.save(profile, Credential.STAGED);
            credential = CredentialState.PRESENT;
            vault.save(clientId, new YandexSessions.Saved(session.token(), session.expiresAt()));
            store.save(profile, Credential.SAVED);
            return Remember.SESSION;
        } catch (IOException | RuntimeException ex) {
            try {
                forgetSession(profile);
            } catch (IOException | RuntimeException cleanup) {
                ex.addSuppressed(cleanup);
            }
            LOG.log(Level.WARNING, "Unable to remember Yandex session", ex);
            return Remember.PROFILE;
        }
    }

    void clear() throws IOException {
        deleteCredential();
        try {
            profiles.get().delete();
        } catch (IOException | RuntimeException ex) {
            throw new YandexAuthException(STORE_DELETE, ex);
        }
    }

    void forgetSession(Profile profile) throws IOException {
        deleteCredential();
        profiles.get().save(profile, Credential.NONE);
    }

    boolean hasCredential() {
        return credential == CredentialState.PRESENT;
    }

    private void deleteCredential() throws YandexAuthException {
        if (credential == CredentialState.NONE) return;
        try {
            // Missing or unreadable metadata can still have a corresponding vault entry.
            if (!sessions.get().delete() && credential == CredentialState.PRESENT) {
                throw new IOException("System credential store is unavailable");
            }
            credential = CredentialState.NONE;
        } catch (IOException | RuntimeException ex) {
            throw new YandexAuthException(STORE_DELETE, ex);
        }
    }
}
