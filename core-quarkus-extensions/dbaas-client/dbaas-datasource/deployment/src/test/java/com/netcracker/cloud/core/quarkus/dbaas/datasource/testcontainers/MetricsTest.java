package com.netcracker.cloud.core.quarkus.dbaas.datasource.testcontainers;

import com.netcracker.cloud.framework.contexts.tenant.context.TenantContext;
import com.netcracker.cloud.core.quarkus.dbaas.datasource.service.DbaaSPostgresDbCreationService;
import com.netcracker.cloud.core.quarkus.dbaas.datasource.testcontainers.configuration.PostgresqlContainerResource;
import com.netcracker.cloud.dbaas.client.entity.database.PostgresDatabase;
import com.netcracker.cloud.dbaas.client.management.DbaasDbClassifier;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import lombok.NoArgsConstructor;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.netcracker.cloud.core.quarkus.dbaas.datasource.testcontainers.configuration.TestUtils.FIRST_TENANT_ID;
import static com.netcracker.cloud.core.quarkus.dbaas.datasource.testcontainers.configuration.TestUtils.MICROSERVICE_CLASSIFIER_BUILDER;
import static com.netcracker.cloud.core.quarkus.dbaas.datasource.testcontainers.configuration.TestUtils.SECOND_TENANT_ID;
import static com.netcracker.cloud.core.quarkus.dbaas.datasource.testcontainers.configuration.TestUtils.TENANT_CLASSIFIER_BUILDER;
import static com.netcracker.cloud.dbaas.client.DbaasConst.SCOPE;
import static com.netcracker.cloud.dbaas.client.DbaasConst.SERVICE;
import static com.netcracker.cloud.dbaas.client.DbaasConst.TENANT;
import static com.netcracker.cloud.dbaas.client.DbaasConst.TENANT_ID;
import static com.netcracker.cloud.dbaas.client.metrics.DatabaseMetricProperties.CLASSIFIER_TAG_PREFIX;

@QuarkusTestResource(PostgresqlContainerResource.class)
@TestProfile(MetricsTest.MetricsEnabledTestProfile.class)
@QuarkusTest
class MetricsTest {

    @Inject
    DbaaSPostgresDbCreationService creationService;

    @Test
    void testMetricsRegisteredForDatasources() {
        DbaasDbClassifier serviceClassifier = MICROSERVICE_CLASSIFIER_BUILDER.build();

        TenantContext.set(FIRST_TENANT_ID);
        DbaasDbClassifier firstTenantClassifier = TENANT_CLASSIFIER_BUILDER.build();

        TenantContext.set(SECOND_TENANT_ID);
        DbaasDbClassifier secondTenantClassifier = TENANT_CLASSIFIER_BUILDER.build();

        Assertions.assertNotEquals(serviceClassifier, firstTenantClassifier);
        Assertions.assertNotEquals(serviceClassifier, secondTenantClassifier);
        Assertions.assertNotEquals(firstTenantClassifier, secondTenantClassifier);

        PostgresDatabase serviceDb = creationService.getOrCreatePostgresDatabase(serviceClassifier);
        PostgresDatabase firstTenantDb = creationService.getOrCreatePostgresDatabase(firstTenantClassifier);
        PostgresDatabase secondTenantDb = creationService.getOrCreatePostgresDatabase(secondTenantClassifier);

        MeterRegistry meterRegistry = Metrics.globalRegistry;
        List<Meter> meters = meterRegistry.getMeters();
        Assertions.assertTrue(meters.stream().anyMatch(meter -> serviceDb.getName().equals(meter.getId().getTag("name"))
                && meter.getId().getTag(CLASSIFIER_TAG_PREFIX + SCOPE).equals(SERVICE)));

        Assertions.assertTrue(meters.stream().anyMatch(meter -> firstTenantDb.getName().equals(meter.getId().getTag("name"))
                && meter.getId().getTag(CLASSIFIER_TAG_PREFIX + SCOPE).equals(TENANT)
                && meter.getId().getTag(CLASSIFIER_TAG_PREFIX + TENANT_ID).equals(FIRST_TENANT_ID)));

        Assertions.assertTrue(meters.stream().anyMatch(meter -> secondTenantDb.getName().equals(meter.getId().getTag("name"))
                && meter.getId().getTag(CLASSIFIER_TAG_PREFIX + SCOPE).equals(TENANT)
                && meter.getId().getTag(CLASSIFIER_TAG_PREFIX + TENANT_ID).equals(SECOND_TENANT_ID)));

        PrometheusMeterRegistry prometheus = Metrics.globalRegistry.getRegistries().stream()
                .filter(PrometheusMeterRegistry.class::isInstance)
                .map(PrometheusMeterRegistry.class::cast)
                .findFirst()
                .orElseThrow();
        List<Meter> exported = prometheus.getMeters().stream()
                .filter(meter -> meter.getId().getName().startsWith("agroal."))
                .toList();
        Assertions.assertFalse(exported.isEmpty(), "No DBaaS agroal meters in Prometheus");
        Assertions.assertTrue(exported.stream().noneMatch(meter -> meter.getId().getTag("datasource") != null),
                () -> "Quarkus datasource meters are still named agroal.*: " + tagKeys(exported));
        Assertions.assertTrue(exported.stream()
                        .allMatch(meter -> meter.getId().getTag(CLASSIFIER_TAG_PREFIX + SCOPE) != null),
                () -> "DBaaS classifier tags are missing: " + tagKeys(exported));

        List<Meter> exportedQuarkus = prometheus.getMeters().stream()
                .filter(meter -> meter.getId().getName().startsWith("quarkus.agroal."))
                .toList();
        Assertions.assertFalse(exportedQuarkus.isEmpty(), "Quarkus agroal meters are not exported");
        Assertions.assertTrue(exportedQuarkus.stream().allMatch(meter -> meter.getId().getTag("datasource") != null),
                () -> "Unexpected meters under quarkus.agroal.*: " + tagKeys(exportedQuarkus));
    }

    private static List<String> tagKeys(List<Meter> meters) {
        return meters.stream()
                .map(meter -> meter.getId().getName() + meter.getId().getTags().stream()
                        .map(tag -> tag.getKey()).sorted().toList())
                .distinct()
                .toList();
    }

    @NoArgsConstructor
    protected static final class MetricsEnabledTestProfile implements QuarkusTestProfile {

        @Override
        public Map<String, String> getConfigOverrides() {
            Map<String, String> properties = new HashMap<>();
            properties.put("quarkus.micrometer.enabled", "true");
            properties.put("quarkus.micrometer.export.prometheus.enabled", "true");
            properties.put("quarkus.datasource.metrics.enabled", "true");
            properties.put("quarkus.dbaas.datasource.main-type", "service");
            return properties;
        }
    }
}
