package com.netcracker.cloud.security.core.utils.tls;

import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;
import java.security.KeyStore;
import java.util.Iterator;
import java.util.ServiceConfigurationError;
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
        TlsConfig tlsConfig = selectTlsConfig(TlsUtils.class.getClassLoader(),
                Thread.currentThread().getContextClassLoader());
        if (tlsConfig == null) {
            throw new TlsInitializationException("Service loader failed to load TlsConfig service");
        }
        log.info("Using TlsConfig implementation {}", tlsConfig.getClass().getName());
        tlsConfig.load();
        return tlsConfig;
    }

    /**
     * Chooses the TlsConfig with the highest priority.
     * <p>
     * Providers visible to the classloader that defined this class are always considered, and any failure to load
     * them is fatal. Providers visible through the thread context classloader (or the system classloader when the
     * context classloader is null) are considered as well. A context provider whose TlsConfig type comes from a
     * different classloader is logged and skipped; other context-provider failures, such as a provider that cannot
     * be instantiated, are propagated so a broken provider cannot silently fall back to DefaultTlsConfig. On equal
     * priority the provider from the defining classloader wins.
     * <p>
     * The context classloader is sampled once when TlsUtils is initialized.
     */
    static TlsConfig selectTlsConfig(ClassLoader owner, ClassLoader contextLoader) {
        TlsConfig best = findHighestPriority(owner, false);
        ClassLoader effectiveContextLoader = contextLoader != null
                ? contextLoader
                : ClassLoader.getSystemClassLoader();
        if (effectiveContextLoader != null && effectiveContextLoader != owner) {
            TlsConfig fromContext = findHighestPriority(effectiveContextLoader, true);
            if (fromContext != null && (best == null || fromContext.priority() > best.priority())) {
                best = fromContext;
            }
        }
        return best;
    }

    private static TlsConfig findHighestPriority(ClassLoader classLoader, boolean ignoreIncompatibleProviders) {
        TlsConfig best = null;
        Iterator<TlsConfig> iterator = ServiceLoader.load(TlsConfig.class, classLoader).iterator();
        while (iterator.hasNext()) {
            TlsConfig candidate;
            try {
                candidate = iterator.next();
            } catch (ServiceConfigurationError e) {
                if (ignoreIncompatibleProviders && isIncompatibleProvider(e)) {
                    log.warn("Ignoring incompatible TlsConfig provider visible through classloader {}", classLoader, e);
                    continue;
                }
                String message = "Failed to load a TlsConfig provider through classloader " + classLoader
                        + ": " + e.getMessage();
                throw new ServiceConfigurationError(message, e);
            }
            if (best == null || candidate.priority() > best.priority()) {
                best = candidate;
            }
        }
        return best;
    }

    private static boolean isIncompatibleProvider(ServiceConfigurationError error) {
        return error.getCause() == null
                && error.getMessage() != null
                && error.getMessage().contains("not a subtype");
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
