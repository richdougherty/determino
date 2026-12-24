package examples.jdk;

import java.net.Socket;
import java.nio.channels.SocketChannel;
import java.util.function.Supplier;

/**
 * A method reference to a method a JDK copy inherits from its superclass: javac names the declaring class in the
 * reference (AbstractInterruptibleChannel.close), where an ordinary call names the receiver's type. The rewriter's
 * stub for it used to call the declaring class with the copy as receiver, a VerifyError.
 */
public class ChannelMethodReference {
    interface Throwing { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        try (SocketChannel channel = SocketChannel.open()) {
            Throwing close = channel::close;
            close.run();
            Supplier<Boolean> open = channel::isOpen;
            Supplier<Boolean> connected = channel::isConnected;
            Socket socket = new Socket();
            Throwing closeSocket = socket::close;
            closeSocket.run();
            Supplier<Boolean> socketClosed = socket::isClosed;
            Supplier<String> name = "abc"::toUpperCase;
            System.out.println("refs=" + open.get() + "|" + connected.get() + "|" + socketClosed.get() + "|" + name.get());
        }
    }
}
