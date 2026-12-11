package com.netcracker.cloud.security.core.utils.tls;

import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;
import java.security.KeyStore;
import java.util.Comparator;
import java.util.ServiceLoader;

@SuppressWarnings("UnusedReturnValue")
public class TlsUtils {
    // Declared before INSTANCE: static initializers run in textual order.
    private static final Logger log = LoggerFactory.getLogger(TlsUtils.class);
    private static final TlsConfig INSTANCE = getTlsConfig();

    private TlsUtils() {
    }

    @NotNull
    private static TlsConfig getTlsConfig() {
        ServiceLoader<TlsConfig> loader = ServiceLoader.load(TlsConfig.class, TlsUtils.class.getClassLoader());

        TlsConfig tlsConfig = loader
                .stream()
                .map(ServiceLoader.Provider::get)
                .max(Comparator.comparingInt(TlsConfig::priority))
                .orElseThrow(()->new Error("Service loader failed to load TlsConfig service: " + loader.getClass().getName()));

        log.debug("Selected TlsConfig provider {} from classloader {}",
                tlsConfig.getClass().getName(), tlsConfig.getClass().getClassLoader());
        tlsConfig.load();
        return tlsConfig;
    }

    public static SSLContext createSSLContext(KeyStore trustStore, KeyStore keyStore, String keyPassword) {
        return INSTANCE.createSSLContext(trustStore, keyStore, keyPassword);
    }

    public static boolean isInternalTlsEnabled() {
        return INSTANCE.isInternalTlsEnabled();
    }

    public static String getKeyStoreType() {
        return INSTANCE.getKeyStoreType();
    }

    public static String getTrustStoreType() {
        return INSTANCE.getTrustStoreType();
    }

    public static String getKeyStorePath() {
        return INSTANCE.getKeyStorePath();
    }

    public static String getTrustStorePath() {
        return INSTANCE.getTrustStorePath();
    }

    public static String getCaCertificatePath() {
        return INSTANCE.getCaCertificatePath();
    }

    public static String getCertificateStorePassword() {
        return INSTANCE.getCertificateStorePassword();
    }

    public static KeyStore getKeyStore() {
        return INSTANCE.getKeyStore();
    }

    public static KeyStore getTrustStore() {
        return INSTANCE.getTrustStore();
    }

    public static X509KeyManager getKeyManager() {
        return INSTANCE.getKeyManager();
    }

    public static X509TrustManager getTrustManager() {
        return INSTANCE.getTrustManager();
    }

    public static SSLContext getSslContext() {
        return INSTANCE.getSslContext();
    }

    public static String selectUrl(String httpUrl, String httpsUrl) {
        return INSTANCE.isInternalTlsEnabled() ? httpsUrl : httpUrl;
    }
}
