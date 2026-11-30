package com.luminaread.service;

import java.io.IOException;

/** Classifies sign-in failures independently of the text shown to a user. */
public final class YandexAuthException extends IOException {
    public enum Reason {
        CONFIGURATION, CALLBACK, CALLBACK_BUSY, CALLBACK_TIMEOUT, BROWSER, NETWORK, TIMEOUT,
        PROVIDER, REAUTH_REQUIRED, PROTOCOL, STORE_READ, STORE_SAVE, STORE_DELETE, LOGOUT_INTERRUPTED
    }

    private final Reason reason;
    private final int providerStatus;
    private final String providerCode;

    YandexAuthException(Reason reason) {
        this(reason, null);
    }

    YandexAuthException(Reason reason, Throwable cause) {
        this(reason, cause, 0, "");
    }

    static YandexAuthException provider(Reason reason, int status, String code, Throwable cause) {
        return new YandexAuthException(reason, cause, status, code);
    }

    private YandexAuthException(Reason reason, Throwable cause, int status, String code) {
        super(status == 0 ? reason.name() : reason.name() + " (HTTP " + status + ", " + code + ")", cause);
        this.reason = reason;
        this.providerStatus = status;
        this.providerCode = code;
    }

    public Reason reason() { return reason; }
    public int providerStatus() { return providerStatus; }
    public String providerCode() { return providerCode; }
}
