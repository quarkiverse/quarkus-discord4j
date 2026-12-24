package io.quarkiverse.discord4j.runtime;

import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.epoll.EpollDatagramChannel;
import io.netty.channel.epoll.EpollEventLoopGroup;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import reactor.netty.resources.LoopResources;

/**
 * Runs Reactor Netty on the event loop managed by Quarkus.
 * <p>
 * Discord4J 3.3 depends on Reactor Netty 1.3, which looks for Netty 4.2 classes when it selects the channel for an event
 * loop, while Quarkus 3 provides Netty 4.1. Selecting the channel here keeps the Netty version provided by Quarkus.
 */
public record QuarkusLoopResources(EventLoopGroup eventLoopGroup) implements LoopResources {

    @Override
    public EventLoopGroup onServer(boolean useNative) {
        return eventLoopGroup;
    }

    @Override
    public <C extends Channel> C onChannel(Class<C> channelType, EventLoopGroup group) {
        EventLoopGroup owner = owner(group);
        if (owner instanceof NioEventLoopGroup) {
            if (channelType == SocketChannel.class) {
                return channelType.cast(new NioSocketChannel());
            }
            if (channelType == DatagramChannel.class) {
                return channelType.cast(new NioDatagramChannel());
            }
        } else if (owner instanceof EpollEventLoopGroup) {
            if (channelType == SocketChannel.class) {
                return channelType.cast(new EpollSocketChannel());
            }
            if (channelType == DatagramChannel.class) {
                return channelType.cast(new EpollDatagramChannel());
            }
        }
        return LoopResources.super.onChannel(channelType, group);
    }

    @Override
    public <C extends Channel> Class<? extends C> onChannelClass(Class<C> channelType, EventLoopGroup group) {
        EventLoopGroup owner = owner(group);
        if (owner instanceof NioEventLoopGroup) {
            if (channelType == SocketChannel.class) {
                return NioSocketChannel.class.asSubclass(channelType);
            }
            if (channelType == DatagramChannel.class) {
                return NioDatagramChannel.class.asSubclass(channelType);
            }
        } else if (owner instanceof EpollEventLoopGroup) {
            if (channelType == SocketChannel.class) {
                return EpollSocketChannel.class.asSubclass(channelType);
            }
            if (channelType == DatagramChannel.class) {
                return EpollDatagramChannel.class.asSubclass(channelType);
            }
        }
        return LoopResources.super.onChannelClass(channelType, group);
    }

    private static EventLoopGroup owner(EventLoopGroup group) {
        return group instanceof EventLoop eventLoop && eventLoop.parent() != null ? eventLoop.parent() : group;
    }
}
