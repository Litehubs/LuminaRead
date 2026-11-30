package com.luminaread.service;

import com.luminaread.service.YandexAuthService.Profile;
import com.luminaread.service.YandexAuthService.Remember;

import java.io.IOException;
import java.time.Instant;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.luminaread.service.YandexAuthException.Reason.*;
import static com.luminaread.service.YandexProfileStore.Credential.*;

/** Coordinates the profile file and secure vault. State changes run on the auth executor. */
final class YandexAccountStore {
    private static final Logger LOG = Logger.getLogger(YandexAccountStore.class.getName());
    private final Supplier<YandexProfileStore> profiles;
    private final Supplier<YandexSessions> sessions;
    private boolean hasCredential;

    YandexAccountStore(Supplier<YandexProfileStore> profiles, Supplier<YandexSessions> sessions) {
        this.profiles = profiles;
        this.sessions = sessions;
    }

    YandexProfileStore.Saved load() throws YandexAuthException {
        try {
            var saved = profiles.get().load();
            hasCredential = saved != null && saved.credential() != NONE;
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
            store.save(profile, NONE);
        } catch (IOException | RuntimeException ex) {
            throw new YandexAuthException(STORE_SAVE, ex);
        }
        try {
            var vault = sessions.get();
            if (!vault.available() || !session.expiresAt().isAfter(Instant.now())) return Remember.PROFILE;
            // Record that cleanup is needed before writing to the other store.
            store.save(profile, STAGED);
            hasCredential = true;
            vault.save(clientId, new YandexSessions.Saved(session.token(), session.expiresAt()));
            store.save(profile, SAVED);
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
        profiles.get().save(profile, NONE);
    }

    boolean hasCredential() {
        return hasCredential;
    }

    private void deleteCredential() throws YandexAuthException {
        if (!hasCredential) return;
        try {
            var vault = sessions.get();
            if (!vault.available()) throw new IOException("System credential store is unavailable");
            vault.delete();
            hasCredential = false;
        } catch (IOException | RuntimeException ex) {
            throw new YandexAuthException(STORE_DELETE, ex);
        }
    }
}
