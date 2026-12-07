package com.netcracker.cloud.core.quarkus.dbaas.datasource.metrics;

import com.netcracker.cloud.dbaas.client.metrics.DbaasMetricTagsFilter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.micrometer.runtime.MeterRegistryCustomizer;
import jakarta.inject.Singleton;

@Singleton
public class DbaasMeterRegistryCustomizer implements MeterRegistryCustomizer {

    @Override
    public void customize(MeterRegistry registry) {
        DbaasMetricTagsFilter.applyTo(registry);
    }
}
