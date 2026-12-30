import java.io.*;
import java.net.*;

/** A server that greets, and then does what each line says. */
public class Talks {
    static void talk(Socket socket) {
        try (socket) {
            OutputStream out = socket.getOutputStream();
            out.write("hello\n".getBytes());
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            for (String line; (line = in.readLine()) != null; ) {
                String[] words = line.split(" ");
                switch (words[0]) {
                    case "size" -> out.write((line.length() + "\n").getBytes());
                    case "send" -> out.write(new byte[Integer.parseInt(words[1])]);
                    case "wait" -> { Thread.sleep(2000); out.write("now\n".getBytes()); }
                    case "deaf" -> Thread.sleep(1_000_000);
                    case "spin" -> { while (true) Thread.onSpinWait(); }
                    case "bye" -> { out.write("bye\n".getBytes()); return; }
                    case "reset" -> { socket.setSoLinger(true, 0); return; }
                }
            }
        } catch (IOException | InterruptedException e) {
            System.out.println(e);
        }
    }

    public static void main(String[] args) throws IOException {
        try (ServerSocket listener = new ServerSocket(7000, 50, InetAddress.getLoopbackAddress())) {
            while (true) {
                Socket socket = listener.accept();
                new Thread(() -> talk(socket)).start();
            }
        }
    }
}
