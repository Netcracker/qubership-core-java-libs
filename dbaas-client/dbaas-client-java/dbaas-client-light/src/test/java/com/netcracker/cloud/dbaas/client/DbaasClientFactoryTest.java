package com.netcracker.cloud.dbaas.client;

import com.netcracker.cloud.dbaas.client.config.DbaasApiAddress;
import com.netcracker.cloud.dbaas.client.entity.database.type.PostgresDBType;
import com.netcracker.cloud.dbaas.client.exceptions.DbaasException;
import com.netcracker.cloud.security.core.auth.DummyM2MManager;
import com.netcracker.cloud.security.core.auth.M2MManager;
import com.netcracker.cloud.security.core.utils.k8s.M2MAuthMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.matchers.Times;
import org.mockserver.verify.VerificationTimes;

import java.time.Duration;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockserver.integration.ClientAndServer.startClientAndServer;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;

class DbaasClientFactoryTest {

    private static final String PHYSICAL_DATABASES_URL = "/api/v3/dbaas/postgresql/physical_databases";

    private ClientAndServer mockServer;
    private String dbaasUrl;

    @BeforeEach
    void setUp() {
        mockServer = startClientAndServer();
        dbaasUrl = String.format("http://localhost:%d", mockServer.getLocalPort());
        mockServer.when(request().withPath(PHYSICAL_DATABASES_URL))
                .respond(response().withStatusCode(200).withBody("{\"identified\":{}}"));
    }

    @AfterEach
    void tearDown() {
        mockServer.stop();
    }

    @Test
    void authorizesRequestsOnItsOwn() {
        DbaasClient client = DbaasClientFactory.builder()
                .mode(M2MAuthMode.LEGACY)
                .agentAddress(dbaasUrl)
                .legacyToken(() -> "legacy-token")
                .build();

        assertNotNull(client.getPhysicalDatabases("postgresql"));

        mockServer.verify(request().withPath(PHYSICAL_DATABASES_URL).withHeader("Authorization", "Bearer legacy-token"));
    }

    @Test
    void keepsInterceptorsOfItsOwn() {
        DbaasClient client = DbaasClientFactory.builder()
                .mode(M2MAuthMode.LEGACY)
                .agentAddress(dbaasUrl)
                .legacyToken(() -> "legacy-token")
                .httpClient(builder -> builder.addInterceptor(chain ->
                        chain.proceed(chain.request().newBuilder().header("x-own", "header").build())))
                .build();

        assertNotNull(client.getPhysicalDatabases("postgresql"));

        mockServer.verify(request().withPath(PHYSICAL_DATABASES_URL).withHeader("x-own", "header"));
    }

    @Test
    void k8sModeRequiresDbaasAddress() {
        assumeTrue(System.getenv(DbaasApiAddress.DBAAS_ADDRESS_ENV) == null);

        assertThrows(IllegalStateException.class, () -> DbaasClientFactory.builder()
                .mode(M2MAuthMode.K8S)
                .agentAddress(dbaasUrl)
                .build());
    }

    @Test
    void retriesDatabaseCreationUntilDbaasAnswers() {
        String databasesUrl = "/api/v3/dbaas/test-ns/databases";
        mockServer.when(request().withPath(databasesUrl), Times.exactly(1)).respond(response().withStatusCode(503));
        mockServer.when(request().withPath(databasesUrl), Times.exactly(1)).respond(response().withStatusCode(202));
        mockServer.when(request().withPath(databasesUrl)).respond(response().withStatusCode(201)
                .withBody("{\"name\":\"db\",\"namespace\":\"test-ns\"}"));
        mockServer.when(request().withPath("/api-version"))
                .respond(response().withStatusCode(200).withBody("{\"supportedMajors\":[3]}"));

        DbaasClient client = DbaasClientFactory.builder()
                .mode(M2MAuthMode.LEGACY)
                .agentAddress(dbaasUrl)
                .legacyToken(() -> "legacy-token")
                .retryTimeout(Duration.ofSeconds(10))
                .build();

        assertNotNull(client.getOrCreateDatabase(PostgresDBType.INSTANCE, "test-ns",
                Map.of("microserviceName", "ms", "namespace", "test-ns", "scope", "service")));
        mockServer.verify(request().withPath(databasesUrl), VerificationTimes.exactly(3));
    }

    @Test
    void retryTimeoutIsUsedForDatabaseCreation() {
        String databasesUrl = "/api/v3/dbaas/test-ns/databases";
        mockServer.when(request().withPath(databasesUrl)).respond(response().withStatusCode(202));

        DbaasClient client = DbaasClientFactory.builder()
                .mode(M2MAuthMode.LEGACY)
                .agentAddress(dbaasUrl)
                .legacyToken(() -> "legacy-token")
                .retryTimeout(Duration.ofSeconds(5))
                .build();

        Map<String, Object> classifier = Map.of("microserviceName", "ms", "namespace", "test-ns", "scope", "service");

        long started = System.nanoTime();
        assertThrows(DbaasException.class, () -> client.getOrCreateDatabase(PostgresDBType.INSTANCE, "test-ns", classifier));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(elapsedMillis >= 1000 && elapsedMillis < 8000, "elapsed " + elapsedMillis + "ms");
    }

    @Test
    void legacyModeFallsBackToTheDummyToken() {
        assumeTrue(ServiceLoader.load(M2MManager.class).stream()
                .map(ServiceLoader.Provider::get)
                .allMatch(DummyM2MManager.class::isInstance));

        DbaasClient client = DbaasClientFactory.builder()
                .mode(M2MAuthMode.LEGACY)
                .agentAddress(dbaasUrl)
                .build();

        assertNotNull(client.getPhysicalDatabases("postgresql"));

        mockServer.verify(request().withPath(PHYSICAL_DATABASES_URL).withHeader("Authorization", "Bearer dummy"));
    }
}
