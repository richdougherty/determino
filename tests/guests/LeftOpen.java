import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.file.*;

/**
 * Reads the first line of two files and asks a server something. "leaks" forgets to close a file if it is empty, and to close the
 * connection. "closes" closes everything, and keeps its log open to the end on purpose.
 */
public class LeftOpen {
    static Writer log;

    public static void main(String[] args) throws Exception {
        Files.writeString(Path.of("/full"), "first\nsecond\n");
        Files.writeString(Path.of("/empty"), "");
        log = new FileWriter("/log");
        try (ServerSocket server = new ServerSocket(7000, 5, InetAddress.getLoopbackAddress())) {
            Thread answers = new Thread(() -> answer(server), "server");
            answers.start();
            if (args[0].equals("leaks")) {
                System.out.println(leaky("/full") + " " + leaky("/empty") + " " + leakyAsk());
            } else {
                System.out.println(careful("/full") + " " + careful("/empty") + " " + carefulAsk());
            }
            answers.join();
        }
    }

    static String leaky(String file) throws IOException {
        BufferedReader in = new BufferedReader(new FileReader(file));
        String line = in.readLine();
        if (line == null) {
            return "nothing";
        }
        in.close();
        return line;
    }

    static String careful(String file) throws IOException {
        try (BufferedReader in = new BufferedReader(new FileReader(file))) {
            String line = in.readLine();
            return line == null ? "nothing" : line;
        }
    }

    static int leakyAsk() throws IOException {
        SocketChannel channel = SocketChannel.open(new InetSocketAddress(InetAddress.getLoopbackAddress(), 7000));
        return channel.socket().getInputStream().read();
    }

    static int carefulAsk() throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), 7000)) {
            return socket.getInputStream().read();
        }
    }

    static void answer(ServerSocket server) {
        try (Socket socket = server.accept()) {
            socket.getOutputStream().write(42);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
