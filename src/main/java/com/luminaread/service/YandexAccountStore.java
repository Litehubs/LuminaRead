package com.luminaread.service;

import com.luminaread.service.YandexAuthService.Profile;
import com.luminaread.service.YandexAuthService.Remember;
import com.luminaread.service.YandexProfileStore.Credential;

import java.io.IOException;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.luminaread.service.YandexAuthException.Reason.*;

/** Coordinates the profile file and legacy credential cleanup. State changes run on the auth executor. */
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

    void migrate(YandexProfileStore.SavedProfile saved) {
        try {
            deleteCredential();
            if (saved != null && saved.credential() != Credential.NONE && credential == CredentialState.NONE) {
                profiles.get().save(saved.profile(), Credential.NONE);
            }
        } catch (IOException | RuntimeException ex) {
            LOG.log(Level.WARNING, "Unable to remove a legacy Yandex credential", ex);
        }
    }

    Remember remember(Profile profile) throws IOException {
        deleteCredential();
        try {
            profiles.get().save(profile, Credential.NONE);
            return Remember.PROFILE;
        } catch (IOException | RuntimeException ex) {
            throw new YandexAuthException(STORE_SAVE, ex);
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
