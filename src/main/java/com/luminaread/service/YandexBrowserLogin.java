package com.luminaread.service;

import java.io.IOException;
import java.net.BindException;
import java.net.URI;

import static com.luminaread.service.YandexAuthException.Reason.BROWSER;
import static com.luminaread.service.YandexAuthException.Reason.CALLBACK;
import static com.luminaread.service.YandexAuthException.Reason.CALLBACK_BUSY;

/** Owns the PKCE challenge and loopback callback for one browser exchange. */
final class YandexBrowserLogin implements AutoCloseable {
    private final YandexOAuth oauth;
    private final YandexPkce pkce;
    private final YandexCallback callback;
    private final URI redirect;

    private YandexBrowserLogin(YandexOAuth oauth, YandexPkce pkce, YandexCallback callback) {
        this.oauth = oauth;
        this.pkce = pkce;
        this.callback = callback;
        this.redirect = callback.redirectUri();
    }

    static YandexBrowserLogin open(YandexOAuth oauth, int port) throws YandexAuthException {
        YandexPkce pkce = oauth.newPkce();
        try {
            return new YandexBrowserLogin(oauth, pkce, YandexCallback.open(port));
        } catch (BindException ex) {
            throw new YandexAuthException(CALLBACK_BUSY, ex);
        } catch (IOException | SecurityException ex) {
            throw new YandexAuthException(CALLBACK, ex);
        }
    }

    String awaitCode(YandexAuthService.Browser browser) throws IOException, InterruptedException {
        try {
            browser.open(pkce.authorizationUri(redirect, callback.state()));
        } catch (IOException | SecurityException ex) {
            throw new YandexAuthException(BROWSER, ex);
        }
        return callback.awaitCode();
    }

    String clientId() {
        return oauth.clientId();
    }

    YandexOAuth.Session exchange(String code) throws IOException, InterruptedException {
        return oauth.exchange(code, pkce.verifier(), redirect);
    }

    @Override public void close() {
        callback.close();
    }
}
