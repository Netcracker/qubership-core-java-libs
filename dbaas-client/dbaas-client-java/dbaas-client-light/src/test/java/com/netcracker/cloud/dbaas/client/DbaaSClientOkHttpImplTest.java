package com.netcracker.cloud.dbaas.client;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.netcracker.cloud.dbaas.client.entity.*;
import com.netcracker.cloud.dbaas.client.entity.connection.PostgresDBConnection;
import com.netcracker.cloud.dbaas.client.entity.database.AbstractDatabase;
import com.netcracker.cloud.dbaas.client.entity.database.PostgresDatabase;
import com.netcracker.cloud.dbaas.client.entity.database.type.DatabaseType;
import com.netcracker.cloud.dbaas.client.entity.database.type.PostgresDBType;
import com.netcracker.cloud.dbaas.client.exceptions.DbaasException;
import com.netcracker.cloud.dbaas.client.management.DatabaseConfig;
import com.netcracker.cloud.dbaas.client.matchers.RequestUrlMatcher;
import dev.failsafe.FailsafeException;
import okhttp3.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static com.netcracker.cloud.dbaas.client.DbaasClientApiConst.*;
import static com.netcracker.cloud.dbaas.client.DbaasClientApiConst.NAMESPACE;
import static com.netcracker.cloud.dbaas.client.DbaasConst.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class DbaaSClientOkHttpImplTest {

    private static final ObjectMapper JACK = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static final String API_V3_RELEASE_URL = "http://test-ms:8080/api/v3/dbaas/";

    private static final String API_VERSION_URL = "http://test-ms:8080/api-version";
    private static final String DBAAS_POSTGRESQL_URL = "http://test-ms:8080/api/v3/dbaas/postgresql/physical_databases";
    private static final String DATABASES = "/databases";
    private final String TEST_ADAPTER_ID = "test-adapter-id";
    private final String TEST_NAMESPACE = "test-namespace";
    private final String TEST_DB_PREFIX = "test-db-prefix";
    private final String TEST_DB_NAME = "test-db-name";
    private final String TEST_USER = "test-user";
    private final String TEST_PASSWORD = "test-password";
    private final String TEST_PHYS_DB_ID = "test-phys-db-id";

    //    @Mock
    private static OkHttpClient okHttpClient;

    private static DbaaSClientOkHttpImpl dbaaSClientOkHttp;

    private static final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeAll
    public static void init() throws IOException {
        okHttpClient = mockOkHttpClient();
        dbaaSClientOkHttp = new DbaaSClientOkHttpImpl("http://test-ms:8080", okHttpClient, Duration.ofSeconds(2));
    }

    private static OkHttpClient mockOkHttpClient() throws IOException {
        OkHttpClient okHttpClient = mock(OkHttpClient.class);
        Request req = new Request.Builder()
                .url(API_VERSION_URL)
                .get().build();
        Call call = mock(Call.class);
        doReturn(call).when(okHttpClient).newCall(argThat(new RequestUrlMatcher(req)));
        return okHttpClient;
    }

    @BeforeEach
    public void setUp() throws IOException {
        Mockito.reset(okHttpClient);
    }

    @Test
    public void testGetDatabase() throws IOException {
        final Call call = mock(Call.class);
        final Response response = mock(Response.class);
        final ResponseBody responseBody = mock(ResponseBody.class);
        final PostgresDatabase postgresDatabaseSample = getPostgresDatabaseSample();
        final DatabaseType<?, ?> dbType = new DatabaseType<>("postgresql", PostgresDatabase.class);
        final Map<String, Object> classifier = new HashMap<>(2) {{
            put(MICROSERVICE_NAME, "test-ms");
            put(SCOPE, SERVICE);
            put(NAMESPACE, TEST_NAMESPACE);
        }};
        final String userRole = "admin";
        final String url = "http://test-ms:8080" + DBAAS_BASE_URL + "/" + TEST_NAMESPACE + DATABASES + GET_BY_CLASSIFIER + "/" + dbType.getName();
        final Request expectedReq = new Request.Builder()
                .url(url)
                .post(RequestBody.create(JACK.writeValueAsBytes(new GetDatabaseByClassifierRequest(classifier, userRole)), MediaType.parse("application/json"))).build();

        when(okHttpClient.newCall(argThat(new RequestUrlMatcher(expectedReq)))).thenReturn(call);
        when(call.execute()).thenReturn(response);
        when(response.isSuccessful()).thenReturn(true);
        when(response.body()).thenReturn(responseBody);
        when(responseBody.byteStream()).thenReturn(new ByteArrayInputStream(objectMapper.writeValueAsBytes(postgresDatabaseSample)));
        AbstractDatabase<?> actualDatabase = dbaaSClientOkHttp.getDatabase(dbType, TEST_NAMESPACE, userRole, classifier);
        assertEquals(postgresDatabaseSample.getName(), actualDatabase.getName());

        //Test 404
        mockApiVersion();
        when(response.isSuccessful()).thenReturn(false);
        when(response.code()).thenReturn(404);
        actualDatabase = dbaaSClientOkHttp.getDatabase(dbType, TEST_NAMESPACE, userRole, classifier);
        assertNull(actualDatabase);

        //Test response is not successful and not 404
        mockResponseSuccess(false);
        mockApiVersion();
        assertThrows(DbaasException.class, () -> dbaaSClientOkHttp.getDatabase(dbType, TEST_NAMESPACE, userRole, classifier));
    }

    @Test
    public void testGetPhysicalDatabases() throws IOException {
        final Call call = mock(Call.class);
        final Response response = mock(Response.class);
        final ResponseBody responseBody = mock(ResponseBody.class);
        final PhysicalDatabases physicalDatabases = getPhysicalDatabasesSample();
        final Request expectedReq = new Request.Builder()
                .url(DBAAS_POSTGRESQL_URL)
                .get().build();

        when(okHttpClient.newCall(argThat(new RequestUrlMatcher(expectedReq)))).thenReturn(call);
        when(call.execute()).thenReturn(response);
        when(response.isSuccessful()).thenReturn(true);
        when(response.body()).thenReturn(responseBody);
        when(responseBody.byteStream()).thenReturn(new ByteArrayInputStream(objectMapper.writeValueAsBytes(physicalDatabases)));

        final PhysicalDatabases actualPhysicalDatabases = dbaaSClientOkHttp.getPhysicalDatabases("postgresql");
        assertEquals(physicalDatabases.getIdentified().get("pg-physDb").getAdapterId(), actualPhysicalDatabases.getIdentified().get("pg-physDb").getAdapterId());
    }

    @Test
    public void testGetPhysicalDatabasesNotSuccessful() throws IOException {
        mockResponseSuccess(false);
        mockApiVersion();
        assertThrows(DbaasException.class,
                () -> dbaaSClientOkHttp.getPhysicalDatabases("postgresql"));
    }

    @Test
    public void testCreateDatabase() throws IOException {
        final Call call = mock(Call.class);
        final Response response = mock(Response.class);
        final ResponseBody responseBody = mock(ResponseBody.class);
        final PostgresDatabase postgresDatabase = getPostgresDatabaseSample();
        final Map<String, Object> classifier = TestUtil.buildServiceClassifier("test-namespace", "test_name");
        DatabaseConfig parameters = getDbCreateParameters();
        DatabaseCreateRequest body = new DatabaseCreateRequest(classifier, PostgresDBType.INSTANCE.getName(), parameters);
        final Request expectedReq = new Request.Builder()
                .url("http://test-ms:8080/api/v3/dbaas/" + TEST_NAMESPACE + "/databases")
                .put(RequestBody.create(MediaType.parse("application/json"), JACK.writeValueAsBytes(body))).build();

        when(okHttpClient.newCall(argThat(new RequestUrlMatcher(expectedReq)))).thenReturn(call);
        when(call.execute()).thenReturn(response);
        when(response.isSuccessful()).thenReturn(true);
        when(response.body()).thenReturn(responseBody);
        when(responseBody.byteStream()).thenReturn(new ByteArrayInputStream(objectMapper.writeValueAsBytes(postgresDatabase)));
        final PostgresDatabase actualDatabase = dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, classifier,
                DatabaseConfig.builder()
                        .physicalDatabaseId(TEST_PHYS_DB_ID)
                        .backupDisabled(true)
                        .dbNamePrefix(TEST_DB_PREFIX)
                        .build()
        );

        assertEquals(postgresDatabase.getNamespace(), actualDatabase.getNamespace());
        assertEquals(postgresDatabase.getName(), actualDatabase.getName());
    }

    @Test
    public void testWillDoRetryIfAggregatorReturnedAcceptedAndUnavailable() throws IOException {
        final Call call = mock(Call.class);
        final PostgresDatabase postgresDatabase = getPostgresDatabaseSample();
        final Map<String, Object> classifier = TestUtil.buildServiceClassifier("test-namespace", "test_name");
        DatabaseConfig parameters = getDbCreateParameters();
        DatabaseCreateRequest body = new DatabaseCreateRequest(classifier, PostgresDBType.INSTANCE.getName(), parameters);
        final Request expectedReq = new Request.Builder()
                .url("http://test-ms:8080/api/v3/dbaas/" + TEST_NAMESPACE + "/databases")
                .put(RequestBody.create(MediaType.parse("application/json"), JACK.writeValueAsBytes(body))).build();

        final Response acceptedResponse = mock(Response.class);
        doReturn(202).when(acceptedResponse).code();
        final Response unavailableResponse = mock(Response.class);
        doReturn(500).when(unavailableResponse).code();
        when(okHttpClient.newCall(argThat(new RequestUrlMatcher(expectedReq)))).thenReturn(call);
        when(call.execute()).thenReturn(
                acceptedResponse,
                unavailableResponse,
                jsonResponse(201, objectMapper.writeValueAsBytes(postgresDatabase)));
        final PostgresDatabase actualDatabase = dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, classifier,
                parameters);

        assertEquals(postgresDatabase.getNamespace(), actualDatabase.getNamespace());
        assertEquals(postgresDatabase.getName(), actualDatabase.getName());
        // assert there were two retries and one successful call
        verify(call, times(3)).execute();
        verify(acceptedResponse).close();
        verify(unavailableResponse).close();
    }

    @Test
    public void testGetOrCreateDatabaseReachedTimeout() throws IOException {
        final Call call = mock(Call.class);
        final Map<String, Object> classifier = TestUtil.buildServiceClassifier("test-namespace", "test_name");
        DatabaseConfig parameters = getDbCreateParameters();
        DatabaseCreateRequest body = new DatabaseCreateRequest(classifier, PostgresDBType.INSTANCE.getName(), parameters);
        final Request expectedReq = new Request.Builder()
                .url(API_V3_RELEASE_URL + TEST_NAMESPACE + DATABASES)
                .put(RequestBody.create(MediaType.parse("application/json"), JACK.writeValueAsBytes(body))).build();

        final Response response = mock(Response.class);
        doReturn(202).when(response).code();
        when(okHttpClient.newCall(argThat(new RequestUrlMatcher(expectedReq)))).thenReturn(call);
        when(call.execute()).thenReturn(response);
        DbaasException exception = assertThrows(DbaasException.class,
                () -> dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, classifier,
                        parameters));
        String message = exception.getMessage();
        assertEquals("DBaaS is still creating the database (HTTP 202): the retries are over for classifier: "
                + classifier + ", type: " + PostgresDBType.INSTANCE.getName()
                + ". Request url: http://test-ms:8080/api/v3/dbaas/" + TEST_NAMESPACE + "/databases", message);
        verify(call, atLeast(2)).execute();
        verify(response, atLeast(1)).close();
    }

    @Test
    public void testWillDoRetryIfAggregatorReturnedCodeAccepted() throws IOException {
        final Call call = mock(Call.class);
        final PostgresDatabase postgresDatabase = getPostgresDatabaseSample();
        final Map<String, Object> classifier = TestUtil.buildServiceClassifier("test-namespace", "test_name");

        final Response acceptedResponse = mock(Response.class);
        doReturn(202).when(acceptedResponse).code();
        when(okHttpClient.newCall(any())).thenReturn(call);
        when(call.execute()).thenReturn(acceptedResponse, jsonResponse(201, objectMapper.writeValueAsBytes(postgresDatabase)));

        final PostgresDatabase actualDatabase = dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, classifier,
                DatabaseConfig.builder()
                        .physicalDatabaseId(TEST_PHYS_DB_ID)
                        .backupDisabled(true)
                        .dbNamePrefix(TEST_DB_PREFIX)
                        .build());

        assertEquals(postgresDatabase.getNamespace(), actualDatabase.getNamespace());
        assertEquals(postgresDatabase.getName(), actualDatabase.getName());
        // assert there was one retry because dbaas returned 202, and one success
        verify(call, times(2)).execute();
        verify(acceptedResponse).close();
    }

    @Test
    public void testCreateDatabaseNotSuccessful() throws IOException {
        mockResponseSuccess(false);
        assertThrows(DbaasException.class,
                () -> {
                    dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, TestUtil.buildServiceClassifier("test-namespace", "test_name"),
                            DatabaseConfig.builder()
                                    .physicalDatabaseId(TEST_PHYS_DB_ID)
                                    .backupDisabled(true)
                                    .dbNamePrefix(TEST_DB_PREFIX)
                                    .build());
                });
    }

    @Test
    public void testCreateDatabaseWrapsIoExceptionFromRetry() throws IOException {
        final Call call = mock(Call.class);
        final Map<String, Object> classifier = TestUtil.buildServiceClassifier("test-namespace", "test_name");
        final IOException ioException = new IOException("connection reset");
        when(okHttpClient.newCall(any())).thenReturn(call);
        when(call.execute()).thenThrow(ioException);
        DatabaseConfig parameters = getDbCreateParameters();

        DbaasException exception = assertThrows(DbaasException.class,
                () -> dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, classifier, parameters));

        assertSame(ioException, exception.getCause());
        verify(call, atLeast(1)).execute();
    }

    @Test
    public void testCreateDatabasePropagatesRuntimeExceptionFromRetry() throws IOException {
        final Call call = mock(Call.class);
        final Map<String, Object> classifier = TestUtil.buildServiceClassifier("test-namespace", "test_name");
        final IllegalStateException failure = new IllegalStateException("unexpected failure");
        when(okHttpClient.newCall(any())).thenReturn(call);
        when(call.execute()).thenThrow(failure);
        DatabaseConfig parameters = getDbCreateParameters();

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, classifier, parameters));

        assertSame(failure, exception);
        verify(call, atLeast(1)).execute();
    }

    @Test
    public void testCreateDatabaseRethrowsFailsafeExceptionWithoutCause() throws IOException {
        final Call call = mock(Call.class);
        final Map<String, Object> classifier = TestUtil.buildServiceClassifier("test-namespace", "test_name");
        final FailsafeException failure = new FailsafeException();
        when(okHttpClient.newCall(any())).thenReturn(call);
        when(call.execute()).thenThrow(failure);
        DatabaseConfig parameters = getDbCreateParameters();

        FailsafeException exception = assertThrows(FailsafeException.class,
                () -> dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, classifier, parameters));

        assertSame(failure, exception);
        assertNull(exception.getCause());
        verify(call, atLeast(1)).execute();
    }

    @Test
    public void testCreateDatabaseNotSuccessfulWithBodyAndUserRole() throws IOException {
        final Call call = mock(Call.class);
        final Map<String, Object> classifier = TestUtil.buildServiceClassifier("test-namespace", "test_name");
        DatabaseConfig parameters = DatabaseConfig.builder()
                .physicalDatabaseId(TEST_PHYS_DB_ID)
                .backupDisabled(true)
                .dbNamePrefix(TEST_DB_PREFIX)
                .userRole("admin")
                .build();
        DatabaseCreateRequest body = new DatabaseCreateRequest(classifier, PostgresDBType.INSTANCE.getName(), parameters);
        final Request expectedReq = new Request.Builder()
                .url("http://test-ms:8080/api/v3/dbaas/" + TEST_NAMESPACE + "/databases")
                .put(RequestBody.create(MediaType.parse("application/json"), JACK.writeValueAsBytes(body))).build();
        when(okHttpClient.newCall(argThat(new RequestUrlMatcher(expectedReq)))).thenReturn(call);
        when(call.execute()).thenReturn(textResponse(401, "ROLE_IS_NOT_ALLOWED"));

        DbaasException exception = assertThrows(DbaasException.class,
                () -> dbaaSClientOkHttp.getOrCreateDatabase(PostgresDBType.INSTANCE, TEST_NAMESPACE, classifier, parameters));
        assertEquals("Failed to create database with classifier: " + classifier
                + ", type: " + PostgresDBType.INSTANCE.getName() + ", userRole: admin. Request url: http://test-ms:8080/api/v3/dbaas/"
                + TEST_NAMESPACE + "/databases and response code: 401 and body: ROLE_IS_NOT_ALLOWED", exception.getMessage());
        verify(call, times(1)).execute();
    }

    private static Response textResponse(int code, String body) {
        return new Response.Builder()
                .request(new Request.Builder().url("http://test-ms:8080/").build())
                .protocol(Protocol.HTTP_1_1).code(code).message("")
                .body(ResponseBody.create(MediaType.parse("application/json"), body)).build();
    }

    private static Response jsonResponse(int code, byte[] body) {
        return new Response.Builder()
                .request(new Request.Builder().url("http://test-ms:8080/").build())
                .protocol(Protocol.HTTP_1_1).code(code).message("")
                .body(ResponseBody.create(MediaType.parse("application/json"), body)).build();
    }


    @Test
    public void testGetConnectionIsSuccessful() throws IOException {
        final Call call = mock(Call.class);
        final Response response = mock(Response.class);
        final ResponseBody responseBody = mock(ResponseBody.class);
        final PostgresDatabase postgresDatabase = getPostgresDatabaseSample();
        final Map<String, Object> classifier = new HashMap<String, Object>() {
            {
                put("scope", "service");
                put("microserviceName", "test_name");
                put("namespace", "test_namespace");
            }
        };
        GetDatabaseByClassifierRequest getDatabaseByClassifierRequest = new GetDatabaseByClassifierRequest(classifier, null);
        final Request expectedReq = new Request.Builder()
                .url(API_V3_RELEASE_URL + TEST_NAMESPACE + "/databases/get-by-classifier/postgresql")
                .post(RequestBody.create(MediaType.parse("application/json"), JACK.writeValueAsBytes(getDatabaseByClassifierRequest))).build();

        when(okHttpClient.newCall(argThat(new RequestUrlMatcher(expectedReq)))).thenReturn(call);
        when(call.execute()).thenReturn(response);
        when(response.isSuccessful()).thenReturn(true);
        when(response.body()).thenReturn(responseBody);
        when(responseBody.byteStream()).thenReturn(new ByteArrayInputStream(objectMapper.writeValueAsBytes(postgresDatabase)));

        final PostgresDBConnection actualConnection = dbaaSClientOkHttp.getConnection(PostgresDBType.INSTANCE, TEST_NAMESPACE, null, classifier);

        final PostgresDBConnection connection = getPostgresDatabaseSample().getConnectionProperties();
        assertEquals(connection.getUsername(), actualConnection.getUsername());
        assertEquals(connection.getPassword(), actualConnection.getPassword());
    }

    @Test
    public void testGetConnectionReturn404() throws IOException {
        final Call call = mock(Call.class);
        final Response response = mock(Response.class);
        final Map<String, Object> classifier = new HashMap<String, Object>() {
            {
                put("scope", "service");
                put("microserviceName", "test_name");
                put("namespace", "test_namespace");
            }
        };

        when(okHttpClient.newCall(any())).thenReturn(call);
        when(call.execute()).thenReturn(response);
        when(response.code()).thenReturn(404);
        when(response.isSuccessful()).thenReturn(false);

        mockApiVersion();
        assertNull(dbaaSClientOkHttp.getConnection(PostgresDBType.INSTANCE, TEST_NAMESPACE, null, classifier));
    }

    @Test
    public void testCheckDbaaSApiVersion() throws IOException {
        String address = "http://test-ms:8080";
        final Call call = mock(Call.class);
        final Response response = mock(Response.class);
        final ResponseBody responseBody = mock(ResponseBody.class);

        // Prepare the mock response JSON
        String mockApiVersionResponseJson = "{"
                + "\"major\": 3,"
                + "\"minor\": 14,"
                + "\"supportedMajors\": [3],"
                + "\"specs\":["
                + "    {\"specRootUrl\":\"/api\",\"major\":3,\"minor\":14,\"supportedMajors\":[3]},"
                + "    {\"specRootUrl\":\"/api/declarations\",\"major\":1,\"minor\":0,\"supportedMajors\":[1]},"
                + "    {\"specRootUrl\":\"/api/composite\",\"major\":1,\"minor\":0,\"supportedMajors\":[1]}"
                + "]"
                + "}";

        when(okHttpClient.newCall(any())).thenReturn(call);
        when(call.execute()).thenReturn(response);
        when(response.isSuccessful()).thenReturn(true);
        when(response.body()).thenReturn(responseBody);
        when(responseBody.bytes()).thenReturn(mockApiVersionResponseJson.getBytes());

        dbaaSClientOkHttp.checkDbaaSApiVersion(address);
        verify(call, times(1)).execute();

        ObjectMapper objectMapper = new ObjectMapper();
        ApiVersionInfo apiVersionInfo = objectMapper.readValue(mockApiVersionResponseJson, ApiVersionInfo.class);

        // Assert that the major, minor, and supportedMajors fields are correctly processed
        assertEquals(3, apiVersionInfo.getMajor().intValue());
        assertEquals(14, apiVersionInfo.getMinor().intValue());
        assertNotNull(apiVersionInfo.getSupportedMajors());
        assertTrue(apiVersionInfo.getSupportedMajors().contains(3));
    }

    @Test
    public void testCheckDbaaSApiVersionWithoutTopLevelFields() throws IOException {
        String address = "http://test-ms:8080";
        final Call call = mock(Call.class);
        final Response response = mock(Response.class);
        final ResponseBody responseBody = mock(ResponseBody.class);

        String mockApiVersionResponseJson = "{"
                + "\"specs\":["
                + "    {\"specRootUrl\":\"/api\",\"major\":3,\"minor\":9,\"supportedMajors\":[3]},"
                + "    {\"specRootUrl\":\"/api/declarations\",\"major\":1,\"minor\":0,\"supportedMajors\":[1]},"
                + "    {\"specRootUrl\":\"/api/composite\",\"major\":1,\"minor\":0,\"supportedMajors\":[1]}"
                + "]"
                + "}";

        when(okHttpClient.newCall(any())).thenReturn(call);
        when(call.execute()).thenReturn(response);
        when(response.isSuccessful()).thenReturn(true);
        when(response.body()).thenReturn(responseBody);
        when(responseBody.bytes()).thenReturn(mockApiVersionResponseJson.getBytes());

        dbaaSClientOkHttp.checkDbaaSApiVersion(address);
        verify(call, times(1)).execute();

        ObjectMapper objectMapper = new ObjectMapper();
        ApiVersionInfo apiVersionInfo = objectMapper.readValue(mockApiVersionResponseJson, ApiVersionInfo.class);

        // Assert that the major and minor fields are null (since they are not present in the JSON)
        assertNull(apiVersionInfo.getMajor());
        assertNull(apiVersionInfo.getMinor());

        // Assert that the supportedMajors is correctly recieved from the first spec entry
        assertNotNull(apiVersionInfo.getSupportedMajors());
        assertTrue(apiVersionInfo.getSupportedMajors().contains(3));
    }

    private void mockResponseSuccess(boolean successful) throws IOException {
        final Call call = mock(Call.class);
        final Response response = mock(Response.class);

        doReturn(call).when(okHttpClient).newCall(any());
        when(call.execute()).thenReturn(response);
        when(response.isSuccessful()).thenReturn(successful);
    }

    private PhysicalDatabases getPhysicalDatabasesSample() {
        final PhysicalDatabases physicalDatabases = new PhysicalDatabases();
        final PhysicalDatabaseDescription physicalDatabaseDescription = new PhysicalDatabaseDescription();
        physicalDatabaseDescription.setAdapterId(TEST_ADAPTER_ID);
        physicalDatabases.setIdentified(Collections.singletonMap("pg-physDb", physicalDatabaseDescription));
        return physicalDatabases;
    }

    private PostgresDatabase getPostgresDatabaseSample() {
        final PostgresDatabase postgresDatabase = new PostgresDatabase();
        postgresDatabase.setNamespace(TEST_NAMESPACE);
        postgresDatabase.setName(TEST_DB_NAME);
        PostgresDBConnection connection = new PostgresDBConnection();
        connection.setUsername(TEST_USER);
        connection.setPassword(TEST_PASSWORD);
        postgresDatabase.setConnectionProperties(connection);
        return postgresDatabase;
    }

    private DatabaseConfig getDbCreateParameters() {
        return DatabaseConfig.builder()
                .physicalDatabaseId(TEST_PHYS_DB_ID)
                .backupDisabled(true)
                .dbNamePrefix(TEST_DB_PREFIX)
                .build();
    }

    private void mockApiVersion() throws IOException {
        ApiVersionInfo apiVersionInfo = new ApiVersionInfo();
        apiVersionInfo.setSupportedMajors(Arrays.asList(3));
        Request apiVersionReq = new Request.Builder()
                .url("http://test-ms:8080/api-version")
                .get().build();
        final Call apiVersionCall = mock(Call.class);
        final Response apiVersionResponse = mock(Response.class);
        final ResponseBody apiVersionResponseBody = mock(ResponseBody.class);
        when(apiVersionCall.execute()).thenReturn(apiVersionResponse);
        when(apiVersionResponse.isSuccessful()).thenReturn(true);
        when(apiVersionResponse.body()).thenReturn(apiVersionResponseBody);
        when(apiVersionResponseBody.bytes()).thenReturn(objectMapper.writeValueAsBytes(apiVersionInfo));
        doReturn(apiVersionCall).when(okHttpClient).newCall(argThat(new RequestUrlMatcher(apiVersionReq)));
    }
}
