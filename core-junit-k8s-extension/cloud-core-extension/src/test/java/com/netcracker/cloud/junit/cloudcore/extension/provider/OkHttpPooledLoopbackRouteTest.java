package com.netcracker.cloud.junit.cloudcore.extension.provider;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * One OkHttp client keeps the resolved loopback address on its pooled route and dials that address
 * again without asking DNS. Reissuing the address to another host makes the next call hit the wrong listener.
 */
class OkHttpPooledLoopbackRouteTest {

    private static final String GATEWAY_A = "okhttp-pool-gateway-a";
    private static final String GATEWAY_B = "okhttp-pool-gateway-b";

    private OkHttpClient client;

    @BeforeEach
    void setUp() {
        LocalHostAddressGenerator.cleanupAll();
        client = new OkHttpClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
        LocalHostAddressGenerator.cleanupAll();
        LocalHostAddressGenerator.setCurrentIp(InetAddress.getByName("127.0.0.1"));
    }

    @Test
    void pooledClientReachesTheSameHostAfterItsAddressIsReissued() throws Exception {
        int port = freePort();
        LocalHostAddressGenerator.setup();

        try (Listeners listeners = listen(publish(GATEWAY_A, GATEWAY_B), port)) {
            assertEquals(GATEWAY_A, http(GATEWAY_A, port));
        }

        LocalHostAddressGenerator.cleanup(GATEWAY_A, () -> true);
        LocalHostAddressGenerator.cleanup(GATEWAY_B, () -> true);
        LocalHostAddressGenerator.setup();

        try (Listeners listeners = listen(publish(GATEWAY_B, GATEWAY_A), port)) {
            String body = http(GATEWAY_A, port);
            assertEquals(GATEWAY_A, body, "pooled OkHttp call reached " + body);
        }
    }

    private Map<String, InetAddress> publish(String... hosts) {
        Map<String, InetAddress> assignment = new LinkedHashMap<>();
        for (String host : hosts) {
            InetAddress address = LocalHostAddressGenerator.getOrNext(host);
            LocalHostAddressGenerator.put(host, address);
            assignment.put(host, address);
        }
        return assignment;
    }

    private String http(String host, int port) throws IOException {
        Request request = new Request.Builder().url("http://" + host + ":" + port + "/").build();
        try (Response response = client.newCall(request).execute()) {
            assertNotNull(response.body());
            return response.body().string();
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static Listeners listen(Map<String, InetAddress> assignment, int port) throws IOException {
        List<Listener> listeners = new ArrayList<>();
        for (Map.Entry<String, InetAddress> entry : assignment.entrySet()) {
            listeners.add(new Listener(entry.getKey(), entry.getValue(), port));
        }
        return new Listeners(listeners);
    }

    private static final class Listener {
        private final String name;
        private final ServerSocket socket;
        private final List<Socket> accepted = new ArrayList<>();
        private final Thread thread;
        private volatile boolean running = true;

        private Listener(String name, InetAddress address, int port) throws IOException {
            this.name = name;
            this.socket = new ServerSocket();
            this.socket.setReuseAddress(true);
            this.socket.bind(new InetSocketAddress(address, port));
            this.thread = new Thread(this::acceptLoop, "okhttp-pool-" + name);
            this.thread.setDaemon(true);
            this.thread.start();
        }

        private void stop() {
            running = false;
            try {
                socket.close();
            } catch (IOException ignored) {
                // closed
            }
            synchronized (accepted) {
                for (Socket open : accepted) {
                    try {
                        open.close();
                    } catch (IOException ignored) {
                        // closed
                    }
                }
            }
            try {
                thread.join(1000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        private void acceptLoop() {
            while (running) {
                try {
                    Socket acceptedSocket = socket.accept();
                    synchronized (accepted) {
                        accepted.add(acceptedSocket);
                    }
                    acceptedSocket.setSoTimeout(2000);
                    InputStream in = acceptedSocket.getInputStream();
                    byte[] buf = new byte[512];
                    while (in.read(buf) > 0) {
                        break;
                    }
                    byte[] body = name.getBytes(StandardCharsets.UTF_8);
                    String header = "HTTP/1.1 200 OK\r\nContent-Length: " + body.length
                            + "\r\nConnection: keep-alive\r\n\r\n";
                    acceptedSocket.getOutputStream().write(header.getBytes(StandardCharsets.UTF_8));
                    acceptedSocket.getOutputStream().write(body);
                    acceptedSocket.getOutputStream().flush();
                } catch (IOException e) {
                    if (running) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        }
    }

    private static final class Listeners implements AutoCloseable {
        private final List<Listener> listeners;

        private Listeners(List<Listener> listeners) {
            this.listeners = listeners;
        }

        @Override
        public void close() {
            for (Listener listener : listeners) {
                listener.stop();
            }
        }
    }
}
