package com.netcracker.cloud.junit.cloudcore.extension.service;

import com.netcracker.cloud.junit.cloudcore.extension.provider.LocalHostAddressGenerator;
import io.fabric8.kubernetes.api.model.Service;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.LocalPortForward;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
public class PortForwardService {

    private static final String EXTERNAL_NAME_SERVICE_TYPE = "ExternalName";
    private static final String SERVICE_DOMAIN_LABEL = "svc";

    private final Map<Endpoint, LocalPortForward> cache;
    protected final KubernetesClient kubernetesClient;
    @Getter
    protected boolean fqdn;
    @Getter
    protected boolean useFreeLocalPorts;

    public PortForwardService(KubernetesClient kubernetesClient, boolean fqdn, boolean useFreeLocalPorts) {
        this(kubernetesClient, new ConcurrentHashMap<>(), fqdn, useFreeLocalPorts);
    }

    public PortForwardService(KubernetesClient kubernetesClient, Map<Endpoint, LocalPortForward> cache,
                              boolean fqdn, boolean useFreeLocalPorts) {
        this.kubernetesClient = kubernetesClient;
        this.cache = cache;
        this.fqdn = fqdn;
        this.useFreeLocalPorts = useFreeLocalPorts;
    }

    public synchronized <T> T portForward(BasePortForwardParams<T> params) {
        String name = params.getName();
        int targetPort = params.getPort();
        String namespace = Optional.ofNullable(params.getNamespace()).orElseGet(kubernetesClient::getNamespace);
        String cloud = kubernetesClient.getMasterUrl().getHost();
        int localPort = useFreeLocalPorts ? 0 : targetPort;
        // i.e. my-svc.my-namespace.svc.cluster-domain.example
        String host = fqdn ? String.format("%s.svc.%s", params.host(namespace), cloud) : params.host(namespace);
        Endpoint endpoint = new Endpoint(host, targetPort);
        LocalPortForward portForward = cache.get(endpoint);
        if (portForward != null) {
            log.debug("Port forward for endpoint '{}:{}' already opened", host, targetPort);
        } else {
            InetAddress inetAddress;
            do {
                inetAddress = LocalHostAddressGenerator.getOrNext(host);
                try {
                    if (params instanceof PodPortForwardParams) {
                        portForward = kubernetesClient.pods().inNamespace(namespace).withName(name)
                                .portForward(targetPort, inetAddress, localPort);
                    } else if (params instanceof ServicePortForwardParams || params instanceof UrlPortForwardParams) {
                        ServiceTarget serviceTarget = resolveServiceTarget(namespace, name);
                        portForward = kubernetesClient.services().inNamespace(serviceTarget.namespace())
                                .withName(serviceTarget.name())
                                .portForward(targetPort, inetAddress, localPort);
                    } else {
                        throw new IllegalArgumentException("Unsupported port forward params type: " + params.getClass().getName());
                    }
                } catch (Exception e) {
                    if (!(e.getCause() instanceof BindException)) {
                        throw e;
                    }
                }
            } while (portForward == null);
            LocalHostAddressGenerator.put(host, inetAddress);
            cache.put(endpoint, portForward);
            log.info("Created port forward {}:{} for endpoint {}:{}", host, portForward.getLocalPort(), host, targetPort);
            if (!ping(portForward.getLocalAddress(), Duration.ofSeconds(5))) { // todo check if that is working
                log.warn("Port forward ping for endpoint {}:{} failed", host, targetPort);
            }
        }
        return params.supply(new NetSocketAddress(host, portForward.getLocalPort()));
    }

    private ServiceTarget resolveServiceTarget(String namespace, String serviceName) {
        String currentNamespace = namespace;
        String currentServiceName = serviceName;
        boolean followedExternalName = false;
        Set<ServiceTarget> visited = new HashSet<>();
        while (visited.add(new ServiceTarget(currentNamespace, currentServiceName))) {
            Service service = kubernetesClient.services()
                    .inNamespace(currentNamespace)
                    .withName(currentServiceName)
                    .get();
            if (service == null) {
                if (followedExternalName) {
                    throw new IllegalStateException(String.format(
                            "Service '%s' in namespace '%s' referenced by ExternalName service '%s' in namespace '%s' was not found",
                            currentServiceName, currentNamespace, serviceName, namespace));
                }
                return new ServiceTarget(currentNamespace, currentServiceName);
            }
            if (service.getSpec() == null
                    || !EXTERNAL_NAME_SERVICE_TYPE.equalsIgnoreCase(service.getSpec().getType())) {
                return new ServiceTarget(currentNamespace, currentServiceName);
            }
            ServiceTarget target = parseExternalName(service.getSpec().getExternalName(),
                    currentNamespace, currentServiceName);
            log.info("Service {}.{} is ExternalName -> resolving port-forward to {}.{}",
                    currentServiceName, currentNamespace, target.name(), target.namespace());
            currentNamespace = target.namespace();
            currentServiceName = target.name();
            followedExternalName = true;
        }
        throw new IllegalStateException(String.format(
                "ExternalName cycle detected while resolving service '%s' in namespace '%s'",
                serviceName, namespace));
    }

    private static ServiceTarget parseExternalName(String externalName, String namespace, String serviceName) {
        if (externalName == null || externalName.isBlank()) {
            throw new IllegalStateException(String.format(
                    "ExternalName service '%s' in namespace '%s' has empty spec.externalName",
                    serviceName, namespace));
        }
        String normalized = externalName.endsWith(".")
                ? externalName.substring(0, externalName.length() - 1)
                : externalName;
        String[] labels = normalized.split("\\.", -1);
        if (labels.length < 3
                || labels[0].isBlank()
                || labels[1].isBlank()
                || !SERVICE_DOMAIN_LABEL.equalsIgnoreCase(labels[2])) {
            throw new IllegalStateException(String.format(
                    "ExternalName service '%s' in namespace '%s' points to '%s' which is not a Kubernetes service DNS name",
                    serviceName, namespace, externalName));
        }
        return new ServiceTarget(labels[1], labels[0]);
    }

    private record ServiceTarget(String namespace, String name) {
    }

    public void closePortForwards() {
        new HashSet<>(this.cache.keySet()).forEach(this::closePortForward);
        this.cache.clear();
    }

    public void closePortForward(Endpoint endpoint) {
        try {
            LocalPortForward portForward = this.cache.remove(endpoint);
            if (portForward != null) {
                closePortForward(portForward);
                LocalHostAddressGenerator.cleanup(endpoint.host(), () ->
                        this.cache.keySet().stream().noneMatch(end -> Objects.equals(end.host(), endpoint.host())));
                log.info("Closed port forward for endpoint: {}", endpoint);
            }
        } catch (Exception e) {
            log.warn("Error while closing portForwarder, e: {} - {}", e.getClass().getSimpleName(), e.getMessage() != null ? e.getMessage() : "");
        }
    }

    protected void closePortForward(LocalPortForward portForward) {
        try {
            portForward.close();
        } catch (IOException e) {
            log.warn("Error while closing portForwarder, e: {}", e.toString());
        }
    }

    protected boolean ping(InetAddress address, Duration timeout) {
        try {
            return address.isReachable((int) timeout.toMillis());
        } catch (IOException e) {
            return false;
        }
    }
}
