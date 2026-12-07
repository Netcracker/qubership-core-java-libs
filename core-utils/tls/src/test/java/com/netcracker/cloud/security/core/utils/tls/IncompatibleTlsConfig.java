package com.netcracker.cloud.security.core.utils.tls;

/**
 * Provider used to simulate a context classloader that exposes a different TlsConfig type.
 * The test classloader loads this class and its parent child-first, so it is not assignable to the owner's TlsConfig.
 */
public class IncompatibleTlsConfig extends TestTlsConfig {
    @Override
    public int priority() {
        return 300;
    }
}
