package com.netcracker.cloud.security.core.utils.tls;

/**
 * Provider with a higher priority than {@link TestTlsConfig}. It is not registered in the regular
 * test services file; {@link TlsUtilsSelectionTest} registers it only for a separate classloader.
 */
public class ContextOnlyTlsConfig extends TestTlsConfig {
    @Override
    public int priority() {
        return 200;
    }
}
