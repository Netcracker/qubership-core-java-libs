package com.netcracker.cloud.junit.cloudcore.extension.service;

import com.netcracker.cloud.junit.cloudcore.extension.provider.LocalHostAddressGenerator;
import io.fabric8.kubernetes.api.model.Service;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import io.fabric8.kubernetes.api.model.ServiceList;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.LocalPortForward;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.ServiceResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class PortForwardServiceExternalNameTest {

    private static final String SOURCE_NAMESPACE = "source-ns";
    private static final String SOURCE_SERVICE = "source-service";
    private static final String TARGET_NAMESPACE = "target-ns";
    private static final String TARGET_SERVICE = "target-service";
    private static final int PORT = 8080;

    private final Map<String, Service> services = new HashMap<>();
    private final List<String> portForwardTargets = new ArrayList<>();
    private final Map<Endpoint, LocalPortForward> cache = new HashMap<>();
    private MockedStatic<LocalHostAddressGenerator> localHostAddressGenerator;
    private PortForwardService portForwardService;

    @BeforeEach
    void setUp() throws Exception {
        KubernetesClient kubernetesClient = mock(KubernetesClient.class);
        when(kubernetesClient.getNamespace()).thenReturn(SOURCE_NAMESPACE);
        when(kubernetesClient.getMasterUrl()).thenReturn(URI.create("http://test.cloud.com").toURL());

        InetAddress inetAddress = mock(InetAddress.class);
        when(inetAddress.isReachable(anyInt())).thenReturn(true);
        localHostAddressGenerator = mockStatic(LocalHostAddressGenerator.class);
        localHostAddressGenerator.when(() -> LocalHostAddressGenerator.getOrNext(anyString())).thenReturn(inetAddress);

        MixedOperation<Service, ServiceList, ServiceResource<Service>> servicesOperation = mock(ServiceTestMixedOperation.class);
        when(kubernetesClient.services()).thenReturn(servicesOperation);
        when(servicesOperation.inNamespace(anyString())).thenAnswer(invocation -> {
            String namespace = invocation.getArgument(0);
            NonNamespaceOperation<Service, ServiceList, ServiceResource<Service>> namespaceOperation =
                    mock(ServiceTestNonNamespaceOperation.class);
            when(namespaceOperation.withName(anyString())).thenAnswer(nameInvocation -> {
                String name = nameInvocation.getArgument(0);
                ServiceResource<Service> serviceResource = mock(ServiceTestServiceResource.class);
                when(serviceResource.get()).thenReturn(services.get(serviceKey(namespace, name)));
                when(serviceResource.portForward(anyInt(), any(InetAddress.class), anyInt())).thenAnswer(forwardInvocation -> {
                    int targetPort = forwardInvocation.getArgument(0);
                    InetAddress localAddress = forwardInvocation.getArgument(1);
                    int localPort = forwardInvocation.getArgument(2);
                    portForwardTargets.add(serviceKey(namespace, name) + ":" + targetPort);
                    LocalPortForward forward = mock(LocalPortForward.class);
                    when(forward.getLocalAddress()).thenReturn(localAddress);
                    when(forward.getLocalPort()).thenReturn(localPort);
                    return forward;
                });
                return serviceResource;
            });
            return namespaceOperation;
        });
        portForwardService = new PortForwardService(kubernetesClient, cache, false, false);
    }

    @AfterEach
    void tearDown() {
        if (localHostAddressGenerator != null) {
            localHostAddressGenerator.close();
        }
    }

    @Test
    void resolvesExternalNameServiceAndKeepsOriginalEndpoint() {
        addExternalNameService(SOURCE_NAMESPACE, SOURCE_SERVICE,
                TARGET_SERVICE + "." + TARGET_NAMESPACE + ".svc.cluster.local");
        addClusterIpService(TARGET_NAMESPACE, TARGET_SERVICE);

        URL url = portForwardService.portForward(
                ServicePortForwardParams.builderAsUrl(SOURCE_SERVICE, PORT, "http").build());

        String expectedHost = SOURCE_SERVICE + "." + SOURCE_NAMESPACE;
        assertEquals("http://" + expectedHost + ":" + PORT + "/", url.toString());
        assertEquals(List.of(TARGET_NAMESPACE + "/" + TARGET_SERVICE + ":" + PORT), portForwardTargets);
        assertTrue(cache.containsKey(new Endpoint(expectedHost, PORT)));
    }

    @Test
    void resolvesExternalNameChainWithTrailingDotAndCustomClusterDomain() {
        addExternalNameService(SOURCE_NAMESPACE, SOURCE_SERVICE, "middle-service.middle-ns.svc.cluster.local");
        addExternalNameService("middle-ns", "middle-service",
                TARGET_SERVICE + "." + TARGET_NAMESPACE + ".SVC.example.internal.");
        addClusterIpService(TARGET_NAMESPACE, TARGET_SERVICE);

        NetSocketAddress address = portForwardService.portForward(
                ServicePortForwardParams.builder(SOURCE_SERVICE, PORT).build());

        String expectedHost = SOURCE_SERVICE + "." + SOURCE_NAMESPACE;
        assertEquals(expectedHost, address.getHostString());
        assertEquals(PORT, address.getPort());
        assertEquals(List.of(TARGET_NAMESPACE + "/" + TARGET_SERVICE + ":" + PORT), portForwardTargets);
    }

    @Test
    void resolvesExternalNameForUrlPortForwardParams() {
        addExternalNameService(SOURCE_NAMESPACE, SOURCE_SERVICE,
                TARGET_SERVICE + "." + TARGET_NAMESPACE + ".svc.cluster.local");
        addClusterIpService(TARGET_NAMESPACE, TARGET_SERVICE);

        URL url = portForwardService.portForward(UrlPortForwardParams.builderAsUrl(
                "http://" + SOURCE_SERVICE + "." + SOURCE_NAMESPACE + ":" + PORT).build());

        assertEquals("http://" + SOURCE_SERVICE + "." + SOURCE_NAMESPACE + ":" + PORT + "/", url.toString());
        assertEquals(List.of(TARGET_NAMESPACE + "/" + TARGET_SERVICE + ":" + PORT), portForwardTargets);
    }

    @Test
    void failsOnExternalNameCycle() {
        addExternalNameService(SOURCE_NAMESPACE, SOURCE_SERVICE, "second-service.second-ns.svc.cluster.local");
        addExternalNameService("second-ns", "second-service",
                SOURCE_SERVICE + "." + SOURCE_NAMESPACE + ".svc.cluster.local");

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> portForwardService.portForward(ServicePortForwardParams.builder(SOURCE_SERVICE, PORT).build()));

        assertTrue(exception.getMessage().contains("cycle"));
        assertTrue(portForwardTargets.isEmpty());
    }

    @Test
    void failsWhenExternalNameTargetIsMissing() {
        addExternalNameService(SOURCE_NAMESPACE, SOURCE_SERVICE,
                "missing-service." + TARGET_NAMESPACE + ".svc.cluster.local");

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> portForwardService.portForward(ServicePortForwardParams.builder(SOURCE_SERVICE, PORT).build()));

        assertTrue(exception.getMessage().contains("missing-service"));
        assertTrue(portForwardTargets.isEmpty());
    }

    @Test
    void failsOnNonKubernetesExternalName() {
        addExternalNameService(SOURCE_NAMESPACE, SOURCE_SERVICE, "db.example.com");

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> portForwardService.portForward(ServicePortForwardParams.builder(SOURCE_SERVICE, PORT).build()));

        assertTrue(exception.getMessage().contains("not a Kubernetes service DNS name"));
        assertTrue(portForwardTargets.isEmpty());
    }

    @Test
    void failsOnMissingExternalNameValue() {
        addExternalNameService(SOURCE_NAMESPACE, SOURCE_SERVICE, null);

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> portForwardService.portForward(ServicePortForwardParams.builder(SOURCE_SERVICE, PORT).build()));

        assertTrue(exception.getMessage().contains("externalName"));
        assertTrue(portForwardTargets.isEmpty());
    }

    private void addExternalNameService(String namespace, String name, String externalName) {
        Service service = new ServiceBuilder()
                .withNewMetadata().withName(name).withNamespace(namespace).endMetadata()
                .withNewSpec().withType("ExternalName").endSpec()
                .build();
        service.getSpec().setExternalName(externalName);
        services.put(serviceKey(namespace, name), service);
    }

    private void addClusterIpService(String namespace, String name) {
        services.put(serviceKey(namespace, name), new ServiceBuilder()
                .withNewMetadata().withName(name).withNamespace(namespace).endMetadata()
                .withNewSpec().withType("ClusterIP").endSpec()
                .build());
    }

    private static String serviceKey(String namespace, String name) {
        return namespace + "/" + name;
    }

    private interface ServiceTestMixedOperation extends MixedOperation<Service, ServiceList, ServiceResource<Service>> {
    }

    private interface ServiceTestNonNamespaceOperation
            extends NonNamespaceOperation<Service, ServiceList, ServiceResource<Service>> {
    }

    private interface ServiceTestServiceResource extends ServiceResource<Service> {
    }
}
