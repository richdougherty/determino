package determino.replace.java.nio.channels.spi;

import determino.replace.java.nio.channels.Pipe;
import determino.replace.java.nio.channels.Selector;
import determino.replace.java.nio.channels.ServerSocketChannel;
import determino.replace.java.nio.channels.SocketChannel;
import java.io.IOException;

/** The guest's {@code java.nio.channels.spi.SelectorProvider} in the sandbox: the one that makes its channels. */
public class SelectorProvider {
    private static final SelectorProvider PROVIDER = new SelectorProvider();

    protected SelectorProvider() {}

    public static SelectorProvider provider() {
        return PROVIDER;
    }

    public AbstractSelector openSelector() throws IOException {
        return (AbstractSelector) Selector.open();
    }

    public determino.replace.java.nio.channels.DatagramChannel openDatagramChannel() throws IOException {
        return determino.replace.java.nio.channels.DatagramChannel.open();
    }

    public determino.replace.java.nio.channels.DatagramChannel openDatagramChannel(java.net.ProtocolFamily family)
            throws IOException {
        return determino.replace.java.nio.channels.DatagramChannel.open();
    }

    public SocketChannel openSocketChannel() throws IOException {
        return SocketChannel.open();
    }

    public SocketChannel openSocketChannel(java.net.ProtocolFamily family) throws IOException {
        return SocketChannel.open();
    }

    public Pipe openPipe() throws IOException {
        return Pipe.$determino$open();
    }

    public ServerSocketChannel openServerSocketChannel() throws IOException {
        return ServerSocketChannel.open();
    }

    public ServerSocketChannel openServerSocketChannel(java.net.ProtocolFamily family) throws IOException {
        return ServerSocketChannel.open();
    }

    public java.nio.channels.Channel inheritedChannel() {
        return null;
    }
}
