package com.luminaread.service;

import com.luminaread.util.SystemBrowser;

import java.awt.EventQueue;
import java.io.IOException;
import java.net.BindException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.luminaread.service.YandexAuthException.Reason.*;

public final class YandexAuthService {
    public record Profile(String id, String login, String displayName, String defaultEmail) {
        public Profile {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Пустой ID профиля");
            login = login == null ? "" : login;
            displayName = displayName == null ? "" : displayName;
            defaultEmail = defaultEmail == null ? "" : defaultEmail;
        }

        public String title() {
            if (!displayName.isBlank()) return displayName;
            if (!login.isBlank()) return login;
            return "Пользователь Яндекса";
        }
    }

    public enum Status { SIGNED_OUT, SAVED, VERIFIED }
    public enum Remember { NONE, PROFILE, SESSION }

    public record Account(Status status, Profile profile, Remember remember) {
        public Account {
            Objects.requireNonNull(status);
            Objects.requireNonNull(remember);
            if ((status == Status.SIGNED_OUT) != (profile == null)
                    || status == Status.SIGNED_OUT && remember != Remember.NONE
                    || status == Status.SAVED && remember != Remember.PROFILE) {
                throw new IllegalArgumentException("Invalid account state");
            }
        }

        public Account(Status status, Profile profile) {
            this(status, profile, status == Status.SAVED ? Remember.PROFILE : Remember.NONE);
        }
    }

    @FunctionalInterface
    interface Browser {
        void open(URI url) throws IOException;
    }

    private static final Logger LOG = Logger.getLogger(YandexAuthService.class.getName());
    private static final Account SIGNED_OUT = new Account(Status.SIGNED_OUT, null);
    // Local state, credential writes and ownership of the callback port are serialized here.
    private static final ScheduledExecutorService STATE = Executors.newSingleThreadScheduledExecutor(
            task -> daemon(task, "Yandex account state"));
    private static final ExecutorService RESTORE = serialExecutor("Yandex session restore");

    private static final class Holder {
        private static final YandexAuthService INSTANCE = create();
    }

    public static YandexAuthService getInstance() {
        return Holder.INSTANCE;
    }

    private static YandexAuthService create() {
        // Resolve profile paths on the state executor. Failed configuration remains retryable.
        Supplier<Path> dir = () -> Path.of(System.getProperty("user.home"), ".luminaread");
        return new YandexAuthService(() -> YandexConfig.load(dir.get()),
                () -> new YandexProfileStore(dir.get().resolve("yandex_account.json")),
                () -> YandexSessions.system(dir.get()), SystemBrowser::open, YandexCallback.PORT);
    }

    private static ExecutorService serialExecutor(String name) {
        return Executors.newSingleThreadExecutor(task -> daemon(task, name));
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private final Supplier<YandexOAuth> oauth;
    private final YandexAccountStore store;
    private final Browser browser;
    private final int callbackPort;
    private final CompletableFuture<Void> ready;
    private final CopyOnWriteArrayList<Consumer<Account>> listeners = new CopyOnWriteArrayList<>();
    private volatile Account account = SIGNED_OUT;
    private volatile YandexAuthException restoreError;

    // Accessed only on STATE.
    private Login pending;
    private YandexCallback callback;
    private Future<?> restoreTask;
    private long restoreVersion;
    private Future<?> expiry;

    YandexAuthService(YandexOAuth oauth, YandexProfileStore profiles, Browser browser, int callbackPort) {
        this(() -> oauth, () -> profiles, YandexSessions::disabled, browser, callbackPort);
    }

    YandexAuthService(Supplier<YandexOAuth> oauth, Supplier<YandexProfileStore> profiles,
                      Supplier<YandexSessions> sessions, Browser browser, int callbackPort) {
        this.oauth = oauth;
        this.store = new YandexAccountStore(profiles, sessions);
        this.browser = browser;
        this.callbackPort = callbackPort;
        ready = CompletableFuture.runAsync(this::restore, STATE);
    }

    private void restore() {
        try {
            var saved = store.load();
            if (saved == null) return;
            Profile profile = saved.profile();
            publish(new Account(Status.SAVED, profile));
            long version = restoreVersion;
            switch (saved.credential()) {
                case SAVED -> restoreTask = RESTORE.submit(() -> restoreSession(profile, version));
                case STAGED -> forgetSession(profile, version);
                case NONE -> { }
            }
        } catch (YandexAuthException ex) {
            restoreError = ex;
            report("Unable to read saved Yandex profile", ex);
        }
    }

    private void restoreSession(Profile saved, long version) {
        try {
            if (Thread.currentThread().isInterrupted()) return;
            YandexOAuth provider = oauth.get();
            var session = store.readSession(provider.clientId());
            if (session == null) return;
            if (!session.expiresAt().isAfter(Instant.now())) {
                forgetSession(saved, version);
                return;
            }
            Profile profile = provider.validate(session.token());
            if (!profile.id().equals(saved.id())) {
                forgetSession(saved, version);
                return;
            }
            STATE.execute(() -> {
                if (version != restoreVersion || !session.expiresAt().isAfter(Instant.now())) return;
                verifyAccount(profile, Remember.SESSION, session.expiresAt());
            });
        } catch (YandexAuthException ex) {
            if (ex.reason() == REAUTH_REQUIRED) forgetSession(saved, version);
            else report("Unable to verify saved Yandex session", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ex) {
            report("Unable to restore saved Yandex session", ex);
        }
    }

    private void forgetSession(Profile profile, long version) {
        STATE.execute(() -> {
            if (version == restoreVersion) forgetSession(profile);
        });
    }

    private void forgetSession(Profile profile) {
        try {
            store.forgetSession(profile);
        } catch (IOException | RuntimeException ex) {
            report("Unable to remove an invalid Yandex session", ex);
        }
    }

    private void cancelRestore() {
        restoreVersion++;
        if (restoreTask != null) {
            restoreTask.cancel(true);
            restoreTask = null;
        }
    }

    public CompletionStage<Void> ready() {
        return ready.thenRun(() -> {
            var failure = restoreError;
            if (failure != null) throw new CompletionException(failure);
        });
    }

    public Account account() {
        return account;
    }

    /** Receives account changes on the Swing event queue, in publication order. */
    public void addListener(Consumer<Account> listener) {
        listeners.addIfAbsent(Objects.requireNonNull(listener));
    }

    public void removeListener(Consumer<Account> listener) {
        listeners.remove(listener);
    }

    private void publish(Account next) {
        if (next.equals(account)) return;
        account = next;
        var targets = List.copyOf(listeners);
        if (targets.isEmpty()) return;
        EventQueue.invokeLater(() -> {
            for (var listener : targets) {
                if (!listeners.contains(listener)) continue;
                try {
                    listener.accept(next);
                } catch (RuntimeException ex) {
                    report("Unable to deliver Yandex account change", ex);
                }
            }
        });
    }

    public Login beginLogin() {
        return beginLogin(false);
    }

    public Login beginLogin(boolean remember) {
        Login attempt = new Login(this, remember);
        STATE.execute(() -> {
            if (attempt.isCancelled()) return;
            cancelRestore();
            cancelPending();
            pending = attempt;
        });
        return attempt;
    }

    private record BrowserFlow(YandexOAuth oauth, YandexPkce pkce, YandexCallback callback, URI redirect) {}

    private BrowserFlow start(Login attempt) throws IOException {
        requirePending(attempt);
        YandexOAuth provider;
        YandexPkce pkce;
        try {
            provider = oauth.get();
            pkce = provider.newPkce();
        } catch (IllegalArgumentException | SecurityException ex) {
            throw new YandexAuthException(CONFIGURATION, ex);
        }
        try {
            callback = YandexCallback.open(callbackPort);
        } catch (BindException ex) {
            throw new YandexAuthException(CALLBACK_BUSY, ex);
        } catch (IOException | SecurityException ex) {
            throw new YandexAuthException(CALLBACK, ex);
        }
        return new BrowserFlow(provider, pkce, callback, callback.redirectUri());
    }

    private void requirePending(Login attempt) {
        if (pending != attempt || !attempt.isRunning()) throw cancelled();
    }

    private void closeCallback(Login attempt) {
        if (pending != attempt || callback == null) return;
        YandexCallback server = callback;
        callback = null;
        server.close();
    }

    private void retire(Login attempt) {
        if (pending != attempt) return;
        closeCallback(attempt);
        pending = null;
    }

    private void cancelPending() {
        if (pending == null) return;
        Login attempt = pending;
        attempt.interrupt();
        retire(attempt);
    }

    private Profile finish(Login attempt, YandexOAuth provider, YandexOAuth.Session session) throws IOException {
        requirePending(attempt);
        attempt.commit();
        Profile profile = session.profile();
        Remember remember = Remember.NONE;
        try {
            if (attempt.remember) remember = store.remember(provider.clientId(), session);
            else store.clear();
        } catch (IOException ex) {
            updateRememberAfterFailure();
            throw ex;
        }
        restoreError = null;
        verifyAccount(profile, remember, session.expiresAt());
        return profile;
    }

    private void verifyAccount(Profile profile, Remember remember, Instant until) {
        clearExpiry();
        publish(new Account(Status.VERIFIED, profile, remember));
        if (Instant.EPOCH.equals(until)) return;
        long delay = Math.max(0, Duration.between(Instant.now(), until).getSeconds() + 1);
        expiry = STATE.schedule(() -> {
            Account verified = account;
            if (verified.remember() != Remember.NONE && store.hasCredential()) forgetSession(verified.profile());
            publish(verified.remember() == Remember.NONE ? SIGNED_OUT : new Account(Status.SAVED, verified.profile()));
        }, delay, TimeUnit.SECONDS);
    }

    private void clearExpiry() {
        if (expiry != null) {
            expiry.cancel(false);
            expiry = null;
        }
    }

    private void updateRememberAfterFailure() {
        if (account.remember() == Remember.SESSION && !store.hasCredential()) {
            publish(new Account(Status.VERIFIED, account.profile(), Remember.PROFILE));
        }
    }

    public void logout() throws IOException {
        try {
            onState(() -> {
                cancelRestore();
                cancelPending();
                try {
                    store.clear();
                } catch (IOException ex) {
                    updateRememberAfterFailure();
                    throw ex;
                }
                restoreError = null;
                clearExpiry();
                publish(SIGNED_OUT);
                return null;
            });
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new YandexAuthException(LOGOUT_INTERRUPTED, ex);
        }
    }

    private static <T> T onState(Callable<T> task) throws IOException, InterruptedException {
        try {
            return STATE.submit(task).get();
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof IOException error) throw error;
            if (ex.getCause() instanceof RuntimeException error) throw error;
            if (ex.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(ex.getCause());
        }
    }

    private static CancellationException cancelled() {
        return new CancellationException("Вход отменён");
    }

    private static void report(String message, Throwable error) {
        LOG.log(Level.WARNING, message, error);
    }

    /** One browser attempt. Run it off the EDT. Cancellation may interrupt the calling worker. */
    public static final class Login {
        private enum Phase { NEW, RUNNING, COMMITTING, CANCELLED, DONE }

        private final YandexAuthService auth;
        private final boolean remember;
        private Phase phase = Phase.NEW;
        private Thread worker;

        private Login(YandexAuthService auth, boolean remember) {
            this.auth = auth;
            this.remember = remember;
        }

        /** @throws CancellationException if this attempt was cancelled, superseded or already used */
        public Profile run() throws IOException, InterruptedException {
            claim();
            try {
                BrowserFlow flow = onState(() -> auth.start(this));
                checkCancelled();
                try {
                    auth.browser.open(flow.pkce().authorizationUri(flow.redirect(), flow.callback().state()));
                } catch (IOException | SecurityException ex) {
                    throw new YandexAuthException(BROWSER, ex);
                }
                String code = flow.callback().awaitCode();
                STATE.execute(() -> auth.closeCallback(this));
                checkCancelled();
                YandexOAuth.Session session = flow.oauth().exchange(code, flow.pkce().verifier(), flow.redirect());
                return onState(() -> auth.finish(this, flow.oauth(), session));
            } catch (CancellationException ex) {
                throw cancelled();
            } catch (IOException | InterruptedException ex) {
                checkCancelled();
                throw ex;
            } finally {
                done();
                STATE.execute(() -> auth.retire(this));
            }
        }

        public void cancel() {
            interrupt();
            STATE.execute(() -> auth.retire(this));
        }

        private synchronized void claim() {
            if (phase != Phase.NEW) throw cancelled();
            phase = Phase.RUNNING;
            worker = Thread.currentThread();
        }

        private synchronized void commit() {
            if (phase != Phase.RUNNING) throw cancelled();
            phase = Phase.COMMITTING;
        }

        private synchronized void interrupt() {
            if (phase != Phase.NEW && phase != Phase.RUNNING) return;
            phase = Phase.CANCELLED;
            if (worker != null && worker != Thread.currentThread()) worker.interrupt();
        }

        private synchronized boolean isRunning() {
            return phase == Phase.RUNNING;
        }

        private synchronized boolean isCancelled() {
            return phase == Phase.CANCELLED;
        }

        private void checkCancelled() {
            if (isCancelled()) throw cancelled();
        }

        private synchronized void done() {
            worker = null;
            if (phase != Phase.CANCELLED) phase = Phase.DONE;
        }
    }
}
