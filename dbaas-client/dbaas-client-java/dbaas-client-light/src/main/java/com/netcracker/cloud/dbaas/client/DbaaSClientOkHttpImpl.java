package com.netcracker.cloud.dbaas.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.netcracker.cloud.dbaas.client.entity.ApiVersionInfo;
import com.netcracker.cloud.dbaas.client.entity.DatabaseCreateRequest;
import com.netcracker.cloud.dbaas.client.entity.GetDatabaseByClassifierRequest;
import com.netcracker.cloud.dbaas.client.entity.PhysicalDatabases;
import com.netcracker.cloud.dbaas.client.entity.database.AbstractDatabase;
import com.netcracker.cloud.dbaas.client.entity.database.type.DatabaseType;
import com.netcracker.cloud.dbaas.client.exceptions.DbaasException;
import com.netcracker.cloud.dbaas.client.exceptions.DbaasUnavailableException;
import com.netcracker.cloud.dbaas.client.management.DatabaseConfig;
import com.netcracker.cloud.dbaas.client.service.ClassifierChecker;
import dev.failsafe.Failsafe;
import dev.failsafe.FailsafeException;
import dev.failsafe.RetryPolicy;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.netcracker.cloud.dbaas.client.DbaasClientApiConst.*;

@Slf4j
public class DbaaSClientOkHttpImpl implements DbaasClient {
    static final Duration DEFAULT_RETRY_TIMEOUT = Duration.ofMinutes(5);

    private static final MediaType JSON = MediaType.parse("application/json");

    private static final String FAILED = "Failed put request to ";

    private static final String MARSHALLING_FAILED = "Marshalling failed during put request to ";
    private static final ObjectMapper JACK = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private OkHttpClient client;
    private String address;
    private final ClassifierChecker classifierChecker;
    private final RetryPolicy<Response> databaseCreationPolicy;

    public DbaaSClientOkHttpImpl(String address, OkHttpClient client) {
        this(address, client, DEFAULT_RETRY_TIMEOUT);
    }

    DbaaSClientOkHttpImpl(String address, OkHttpClient client,
                          Duration retryTimeout) {
        this.address = address;
        this.client = client == null ? buildDefaultClient() : client;
        classifierChecker = new ClassifierChecker();
        this.databaseCreationPolicy = createRetryPolicy(retryTimeout);
    }

    void checkDbaaSApiVersion(String address) {
        ApiVersionInfo apiVersionInfo;
        Request req = new Request.Builder()
                .url(address + "/api-version")
                .get().build();
        try (Response response = this.client.newCall(req).execute()) {
            if (!response.isSuccessful()) {
                throw new RuntimeException("Error to get current dbaas API version. " +
                        "Your installed dbaas does not support v3 version or there is some problem with connectivity.");
            }
            apiVersionInfo = JACK.readValue(response.body().bytes(), ApiVersionInfo.class);
            if (!apiVersionInfo.getSupportedMajors().contains(3)) {
                throw new RuntimeException("The current version of dbaas-client library is not compatible with dbaas-aggregator. This dbaas-client can only work with dbaas v3 " +
                        "but dbaas-aggregator supports the following api versions: " + apiVersionInfo.getSupportedMajors());
            }
        } catch (IOException exception) {
            throw new RuntimeException("Error to get current dbaas API version.", exception);
        }
    }

    public static OkHttpClient buildDefaultClient() {
        return new OkHttpClient.Builder()
                .build();
    }

    @Override
    public PhysicalDatabases getPhysicalDatabases(String type)
            throws DbaasException, DbaasUnavailableException {
        log.info("Requesting physical databases of type {} from {}",
                type, address);
        String url = address + DBAAS_BASE_URL + "/" + type + PHYSICAL_DATABASES;
        Request req = new Request.Builder()
                .url(url)
                .get().build();
        try (Response response = client.newCall(req).execute()) {
            if (!response.isSuccessful()) {
                checkDbaaSApiVersion(address);
                String message = "Failed to get from " + url + " with code " + response.code() +
                        formatResponseBody(readBody(response));
                log.error(message);
                throw new DbaasException(message);
            }
            return JACK.readValue(response.body().byteStream(), PhysicalDatabases.class);
        } catch (JsonProcessingException e) {
            log.error(MARSHALLING_FAILED + url, e);
            throw new DbaasException(e);
        } catch (IOException ioe) {
            log.error(FAILED + url, ioe);
            throw new DbaasException(ioe);
        }
    }

    @Override
    public <T, D extends AbstractDatabase<T>> D getOrCreateDatabase(final DatabaseType<T, D> type,
                                                                    final String namespace,
                                                                    final Map<String, Object> classifier,
                                                                    final DatabaseConfig databaseConfig) {
        log.info("Requesting database of type {} create from {} for namespace {} and classifier {}",
                type.getName(), address, namespace, classifier);
        classifierChecker.check(classifier);
        DatabaseCreateRequest body = new DatabaseCreateRequest(classifier, type.getName(), databaseConfig);
        Class<? extends D> databaseClass = type.getDatabaseClass();
        String url = address + DBAAS_BASE_URL + "/" + namespace + DATABASES;
        try {
            Request req = new Request.Builder()
                    .url(url)
                    .put(RequestBody.create(JSON, JACK.writeValueAsBytes(body))).build();
            return executeCreateRequest(req, databaseClass, body, url);
        } catch (JsonProcessingException e) {
            log.error(MARSHALLING_FAILED + url, e);
            throw new DbaasException(e);
        } catch (IOException exc) {
            log.error(FAILED + url, exc);
            throw new DbaasException(exc);
        }
    }

    private <T, D extends AbstractDatabase<T>> D executeCreateRequest(Request req, Class<? extends D> databaseClass,
                                                                    DatabaseCreateRequest body, String url) throws IOException {
        try (Response response = executeWithRetries(req)) {
            return processResponse(response, databaseClass, body, url);
        } catch (FailsafeException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw e;
        }
    }

    private static <T, D extends AbstractDatabase<T>> D processResponse(Response response, Class<? extends D> databaseClass,
                                                                        DatabaseCreateRequest createRequest, String url) throws IOException {
        int code = response.code();
        if (code == 202) {
            String message = String.format("DBaaS is still creating the database (HTTP 202): the retries are over for classifier: %s, type: %s%s. Request url: %s",
                    createRequest.getClassifier(), createRequest.getType(), getUserRole(createRequest), url);
            log.error(message);
            throw new DbaasException(message);
        }
        if (!response.isSuccessful()) {
            String message = String.format("Failed to create database with classifier: %s, type: %s%s. Request url: %s and response code: %s%s",
                    createRequest.getClassifier(), createRequest.getType(), getUserRole(createRequest), url, code,
                    formatResponseBody(readBody(response)));
            log.error(message);
            throw new DbaasException(message);
        }
        return JACK.readValue(response.body().byteStream(), databaseClass);
    }

    private static String getUserRole(DatabaseCreateRequest createRequest) {
        String userRole = createRequest.getUserRole();
        return userRole == null || userRole.isBlank() ? "" : ", userRole: " + userRole;
    }

    private static String readBody(Response response) throws IOException {
        ResponseBody body = response.body();
        return body != null ? body.string() : null;
    }

    @Override
    public <T, D extends AbstractDatabase<T>> D getOrCreateDatabase(DatabaseType<T, D> type, String namespace, Map<String, Object> classifier) throws DbaasException, DbaasUnavailableException {
        return getOrCreateDatabase(type, namespace, classifier, DatabaseConfig.builder().build());
    }

    @Override
    @Nullable
    public <T, D extends AbstractDatabase<T>> D getDatabase(DatabaseType<T, D> type,
                                                            String namespace,
                                                            String userRole,
                                                            Map<String, Object> classifier)
            throws DbaasException, DbaasUnavailableException {
        log.info("Requesting get database of type {} and classifier {}",
                type.getName(), classifier);
        classifierChecker.check(classifier);
        Class<? extends D> databaseClass = type.getDatabaseClass();
        String url = address + DBAAS_BASE_URL + "/" + namespace + DATABASES + GET_BY_CLASSIFIER + "/" + type.getName();
        GetDatabaseByClassifierRequest getDatabaseByClassifierRequest = new GetDatabaseByClassifierRequest(classifier, userRole);
        try {
            Request req = new Request.Builder()
                    .url(url)
                    .post(RequestBody.create(JACK.writeValueAsBytes(getDatabaseByClassifierRequest), JSON)).build();
            try (Response response = client.newCall(req).execute()) {
                // HttpStatus Accepted(202) means that database was requested but not ready yet
                if (!response.isSuccessful()) {
                    checkDbaaSApiVersion(address);
                    String message = "Failed get database with classifier: " + classifier + " and type: " + type + " .Url: " + url + " code " + response.code() +
                            formatResponseBody(readBody(response));
                    log.error(message);
                    if (response.code() == 404) return null;
                    throw new DbaasException(message);
                }
                return JACK.readValue(response.body().byteStream(), databaseClass);
            }
        } catch (JsonProcessingException e) {
            log.error(MARSHALLING_FAILED + url, e);
            throw new DbaasException(e);
        } catch (IOException ioe) {
            log.error(FAILED + url, ioe);
            throw new DbaasException(ioe);
        }
    }

    @Override
    @Nullable
    public <T, D extends AbstractDatabase<T>> T getConnection(DatabaseType<T, D> type,
                                                              String namespace,
                                                              String userRole,
                                                              Map<String, Object> classifier) throws DbaasException, DbaasUnavailableException {
        D database = getDatabase(type, namespace, userRole, classifier);
        return database != null ? database.getConnectionProperties() : null;
    }

    private Response executeWithRetries(Request req) {
        return Failsafe.with(databaseCreationPolicy).get(() -> client.newCall(req).execute());
    }

    static RetryPolicy<Response> createRetryPolicy(Duration timeout) {
        return RetryPolicy.<Response>builder()
                .handleResultIf(response -> isRetryableStatus(response.code()))
                .withBackoff(1, 30, TimeUnit.SECONDS.toChronoUnit(), 1.5)
                .withMaxAttempts(-1)
                .withMaxDuration(timeout)
                .onRetryScheduled(event -> {
                    Response response = event.getLastResult();
                    if (response != null) {
                        response.close();
                    }
                })
                .onRetry(event -> {
                            log.debug("Retrying database creation, attempt {} failed with {}",
                                    event.getAttemptCount(), event.getLastResult());
                        }
                )
                .build();
    }

    static boolean isRetryableStatus(int code) {
        return code == 202 || (code >= 500 && code <= 599);
    }

    private static String formatResponseBody(String responseBody) {
        return responseBody != null ? (" and body: " + responseBody) : "";
    }
}
