import java.io.*;
import java.net.*;

/** Connects to a server, waits five seconds, asks it something and waits at most one second for the answer's line. */
public class AsksLater {
    public static void main(String[] args) throws Exception {
        try (Socket socket = new Socket(args[0], Integer.parseInt(args[1]))) {
            socket.setSoTimeout(1000);
            Thread.sleep(5000);
            socket.getOutputStream().write("ask\n".getBytes());
            try {
                System.out.println("answer: " + new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine());
            } catch (SocketTimeoutException e) {
                System.out.println("no answer within a second");
            }
        }
    }
}
