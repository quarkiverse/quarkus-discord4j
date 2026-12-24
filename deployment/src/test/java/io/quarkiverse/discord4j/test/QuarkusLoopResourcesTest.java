package io.quarkiverse.discord4j.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import javax.net.ssl.SSLException;

import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import io.netty.channel.EventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.quarkiverse.discord4j.runtime.QuarkusLoopResources;
import reactor.core.publisher.Mono;
import reactor.netty.Connection;
import reactor.netty.http.client.HttpClient;
import reactor.netty.udp.UdpClient;

public class QuarkusLoopResourcesTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Test
    public void testNioEventLoop() throws Exception {
        verifyConnections(new NioEventLoopGroup(1));
    }

    @Test
    public void testEpollEventLoop() throws Exception {
        assumeTrue(Epoll.isAvailable());
        verifyConnections(new EpollEventLoopGroup(1));
    }

    private void verifyConnections(EventLoopGroup group) throws Exception {
        try {
            QuarkusLoopResources loopResources = new QuarkusLoopResources(group);
            assertEquals("ok", requestOverHttp(HttpClient.create().runOn(loopResources), "http"));
            Throwable failure = assertThrows(RuntimeException.class,
                    () -> requestOverHttp(HttpClient.create().runOn(loopResources).secure(), "https"));
            assertInstanceOf(SSLException.class, failure.getCause(), "The TLS handshake must reach the plain HTTP server");
            assertEquals("ok", sendOverUdp(loopResources));
        } finally {
            group.shutdownGracefully();
        }
    }

    private String requestOverHttp(HttpClient client, String scheme) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.start();
        try {
            return client.get()
                    .uri(scheme + "://localhost:" + server.getAddress().getPort() + "/")
                    .responseContent().aggregate().asString()
                    .block(TIMEOUT);
        } finally {
            server.stop(0);
        }
    }

    private String sendOverUdp(QuarkusLoopResources loopResources) throws Exception {
        try (DatagramSocket receiver = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            receiver.setSoTimeout((int) TIMEOUT.toMillis());
            Connection connection = UdpClient.create().runOn(loopResources)
                    .host(receiver.getLocalAddress().getHostAddress())
                    .port(receiver.getLocalPort())
                    .connectNow(TIMEOUT);
            try {
                connection.outbound().sendString(Mono.just("ok")).then().block(TIMEOUT);
                DatagramPacket packet = new DatagramPacket(new byte[16], 16);
                receiver.receive(packet);
                return new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
            } finally {
                connection.disposeNow();
            }
        }
    }
}
