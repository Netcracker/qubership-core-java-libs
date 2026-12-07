package com.netcracker.cloud.security.core.utils.tls;

/**
 * Provider whose constructor always fails, used to verify that context-provider instantiation failures are not
 * silently ignored.
 */
public class BrokenTlsConfig extends TestTlsConfig {
    public BrokenTlsConfig() {
        throw new IllegalStateException("broken TlsConfig provider");
    }

    @Override
    public int priority() {
        return 300;
    }
}
