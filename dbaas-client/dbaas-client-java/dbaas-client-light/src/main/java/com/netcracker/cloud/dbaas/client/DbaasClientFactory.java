package com.netcracker.cloud.dbaas.client;

import com.netcracker.cloud.dbaas.client.config.DbaasApiAddress;
import com.netcracker.cloud.security.core.auth.M2MManager;
import com.netcracker.cloud.security.core.utils.k8s.AudienceName;
import com.netcracker.cloud.security.core.utils.k8s.M2MAuthMode;
import com.netcracker.cloud.security.core.utils.k8s.M2MClient;
import com.netcracker.cloud.security.core.utils.tls.TlsUtils;
import dev.failsafe.RetryPolicy;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Response;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Builds a {@link DbaasClient} that authorizes its own requests, as {@code M2M_AUTH_MODE} tells it to.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DbaasClientFactory {
    static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(5);

    public static DbaasClient newDbaasClient() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String dbaasAddress;
        private String agentAddress;
        private M2MAuthMode mode;
        private Supplier<String> legacyTokenSupplier;
        private UnaryOperator<OkHttpClient.Builder> httpClientBuilder;
        private Duration retryTimeout;

        private Builder() {
        }

        /**
         * DBaaS API address instead of {@value DbaasApiAddress#DBAAS_ADDRESS_PROPERTY}, used as soon as requests carry
         * a kubernetes token.
         */
        public Builder dbaasAddress(String dbaasAddress) {
            this.dbaasAddress = dbaasAddress;
            return this;
        }

        /**
         * dbaas-agent address used by legacy tokens, {@value DbaasApiAddress#AGENT_ADDRESS_PROPERTY} by default.
         */
        public Builder agentAddress(String agentAddress) {
            this.agentAddress = agentAddress;
            return this;
        }

        /**
         * Authentication mode, {@code M2M_AUTH_MODE} by default.
         */
        public Builder mode(M2MAuthMode mode) {
            this.mode = mode;
            return this;
        }

        /**
         * Legacy token supplier, read only when the mode is not k8s. An {@link M2MManager} service is used when unset.
         */
        public Builder legacyToken(Supplier<String> legacyTokenSupplier) {
            this.legacyTokenSupplier = legacyTokenSupplier;
            return this;
        }

        /**
         * Applies own interceptors and transport settings on top of the ones this factory provides.
         */
        public Builder httpClient(UnaryOperator<OkHttpClient.Builder> httpClientBuilder) {
            this.httpClientBuilder = httpClientBuilder;
            return this;
        }

        /**
         * Longest the client waits for DBaaS to create a database: it keeps repeating the creation request while
         * DBaaS answers 202 or any 5xx until this time runs out, {@link DbaasClientFactory#DEFAULT_TIMEOUT} by default
         */
        public Builder retryTimeout(Duration retryTimeout) {
            this.retryTimeout = retryTimeout;
            return this;
        }

        public DbaasClient build() {
            M2MAuthMode authMode = mode != null ? mode : M2MAuthMode.readFromEnv();
            DbaasApiAddress address = DbaasApiAddress.resolve(authMode, agentAddress, dbaasAddress);
            Duration timeout = retryTimeout != null ? retryTimeout : DEFAULT_TIMEOUT;

            OkHttpClient httpClient = M2MClient.builder()
                    .audience(AudienceName.DBAAS)
                    .agentUrl(address.agentUrl())
                    .mode(authMode)
                    .keycloakTokenSupplier(legacyToken(authMode))
                    .build()
                    .newBuilder()
                    .sslSocketFactory(TlsUtils.getSslContext().getSocketFactory(), TlsUtils.getTrustManager())
                    .build();
            if (httpClientBuilder != null) {
                httpClient = httpClientBuilder.apply(httpClient.newBuilder()).build();
            }

            log.info("DBaaS client sends requests to {} with {} authentication, database creation retries for up to {}",
                    address.url(), authMode, timeout);
            return new DbaaSClientOkHttpImpl(address.url(), httpClient, databaseCreation(timeout));
        }

        private Supplier<String> legacyToken(M2MAuthMode authMode) {
            if (legacyTokenSupplier != null) {
                return legacyTokenSupplier;
            }
            if (authMode == M2MAuthMode.K8S) {
                return null;
            }
            M2MManager manager = M2MManager.loadPreferred();
            return () -> manager.getToken().getTokenValue();
        }
    }

    static RetryPolicy<Response> databaseCreation(Duration timeout) {
        return RetryPolicy.<Response>builder()
                .handleResultIf(response -> isRetryableStatus(response.code()))
                .withBackoff(1, 30, TimeUnit.SECONDS.toChronoUnit(), 1.5)
                .withMaxAttempts(-1)
                .withMaxDuration(timeout)
                .onRetry(event -> log.debug("Retrying database creation, attempt {} failed with {}",
                        event.getAttemptCount(), event.getLastResult()))
                .build();
    }

    static boolean isRetryableStatus(int code) {
        return code == 202 || (code >= 500 && code <= 599);
    }
}
