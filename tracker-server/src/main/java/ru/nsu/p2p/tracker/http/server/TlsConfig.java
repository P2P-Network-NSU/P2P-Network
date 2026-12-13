package ru.nsu.p2p.tracker.http.server;

import java.security.KeyStore;
import java.util.Objects;

public record TlsConfig(
    KeyStore keyStore,
    String certAlias,
    char[] keyPassword
) {
    public TlsConfig {
        Objects.requireNonNull(keyStore);
        Objects.requireNonNull(keyPassword);
        Objects.requireNonNull(certAlias);
        keyPassword = keyPassword.clone();
    }
}