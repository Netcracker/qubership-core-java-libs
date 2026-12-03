package com.netcracker.cloud.core.quarkus.dbaas.datasource.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class DbaasMeterRegistryCustomizerTest {

    private final PrometheusMeterRegistry prometheus = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

    @AfterEach
    void tearDown() {
        prometheus.close();
    }

    @Test
    void conflictingMetersAreDeniedWhenQuarkusAttachesPrometheusToTheComposite() {
        prometheus.throwExceptionOnRegistrationFailure();
        CompositeMeterRegistry composite = new CompositeMeterRegistry();
        Gauge.builder("agroal.active.count", () -> 0L)
                .tag("cl_scope", "service")
                .register(composite);
        Gauge.builder("agroal.active.count", () -> 0L)
                .tag("datasource", "default")
                .register(composite);

        new DbaasMeterRegistryCustomizer().customize(prometheus);

        assertDoesNotThrow(() -> composite.add(prometheus));
        assertNotNull(prometheus.find("agroal.active.count").tag("cl_scope", "service").gauge());
        assertNull(prometheus.find("agroal.active.count").tag("datasource", "default").gauge());
        assertNotNull(prometheus.find("quarkus.agroal.active.count").tag("datasource", "default").gauge());
    }
}
