package com.netcracker.cloud.security.core.utils.tls;

/**
 * Context provider with the same priority as {@link TestTlsConfig}; the owner-classloader provider must win ties.
 */
public class ContextEqualPriorityTlsConfig extends TestTlsConfig {
    @Override
    public int priority() {
        return 100;
    }
}
