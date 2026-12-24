package io.quarkiverse.discord4j.runtime.graal;

import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import reactor.core.publisher.MonoSink;
import reactor.netty.Connection;
import reactor.netty.http.Http3SslContextSpec;
import reactor.netty.http.client.HttpClientConfig;
import reactor.netty.transport.TransportConfig;

/**
 * Replaces the parts of Reactor Netty 1.3 that need Netty 4.2, which cannot be linked in a native image built with the
 * Netty 4.1 provided by Quarkus 3.
 */
class Netty41Substitutions {

    static UnsupportedOperationException http3Unavailable() {
        return new UnsupportedOperationException("HTTP/3 requires Netty 4.2");
    }

    static EventLoopGroup unwrap(EventLoopGroup group) {
        return group instanceof Supplier<?> supplier ? (EventLoopGroup) supplier.get() : group;
    }

    static EventLoopGroup cache(AtomicReference<EventLoopGroup> loops, int threads, ThreadFactory factory) {
        EventLoopGroup current = loops.get();
        if (current != null) {
            return current;
        }
        EventLoopGroup created = new NioEventLoopGroup(threads, factory);
        if (loops.compareAndSet(null, created)) {
            return created;
        }
        created.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
        return loops.get();
    }
}

@TargetClass(className = "reactor.netty.resources.DefaultLoopNIO")
final class DefaultLoopNioSubstitutions {

    @Substitute
    public boolean supportGroup(EventLoopGroup group) {
        return Netty41Substitutions.unwrap(group) instanceof NioEventLoopGroup;
    }
}

@TargetClass(className = "reactor.netty.resources.DefaultLoopEpoll")
final class DefaultLoopEpollSubstitutions {

    @Substitute
    public EventLoopGroup newEventLoopGroup(int threads, ThreadFactory factory) {
        return new EpollEventLoopGroup(threads, factory);
    }

    @Substitute
    public boolean supportGroup(EventLoopGroup group) {
        return Netty41Substitutions.unwrap(group) instanceof EpollEventLoopGroup;
    }
}

@TargetClass(className = "reactor.netty.resources.DefaultLoopResources")
final class DefaultLoopResourcesSubstitutions {

    @Alias
    int workerCount;

    @Alias
    int selectCount;

    @Alias
    AtomicReference<EventLoopGroup> serverLoops;

    @Alias
    AtomicReference<EventLoopGroup> serverSelectLoops;

    @Alias
    static native ThreadFactory threadFactory(DefaultLoopResourcesSubstitutions parent, String prefix);

    @Substitute
    EventLoopGroup cacheNioSelectLoops() {
        return serverSelectLoops == serverLoops ? cacheNioServerLoops()
                : Netty41Substitutions.cache(serverSelectLoops, selectCount, threadFactory(this, "select-nio"));
    }

    @Substitute
    EventLoopGroup cacheNioServerLoops() {
        return Netty41Substitutions.cache(serverLoops, workerCount, threadFactory(this, "nio"));
    }
}

@TargetClass(className = "reactor.netty.ReactorNetty")
final class ReactorNettyFileTransferSubstitutions {

    @Substitute
    static boolean mustChunkFileTransfer(Connection connection, Path file) {
        return true;
    }
}

@TargetClass(className = "reactor.netty.http.internal.Http3")
final class Http3Substitutions {

    @Substitute
    public static boolean isHttp3Available() {
        return false;
    }
}

@TargetClass(Http3SslContextSpec.class)
final class Http3SslContextSpecSubstitutions {

    @Substitute
    public static Http3SslContextSpec forClient() {
        throw Netty41Substitutions.http3Unavailable();
    }
}

@TargetClass(className = "reactor.netty.http.client.Http3ChannelInitializer")
final class Http3ChannelInitializerSubstitutions {

    @Substitute
    protected void initChannel(Channel channel) {
        throw Netty41Substitutions.http3Unavailable();
    }
}

@TargetClass(className = "reactor.netty.http.client.Http3ConnectionProvider", innerClass = "PooledConnectionAllocator")
final class Http3ConnectionAllocatorSubstitutions {

    @Substitute
    static void connect(Channel channel, TransportConfig config, ChannelHandler handler, SocketAddress remoteAddress,
            MonoSink<Connection> sink) {
        sink.error(Netty41Substitutions.http3Unavailable());
    }
}

@TargetClass(HttpClientConfig.class)
final class HttpClientConfigSubstitutions {

    @Substitute
    static void configureHttp3Pipeline(ChannelPipeline pipeline, long maxFieldSectionSize, boolean removeMetricsRecorder,
            boolean removeProxyProvider) {
        throw Netty41Substitutions.http3Unavailable();
    }
}
