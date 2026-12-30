import java.io.*;
import java.net.*;

public class Client {
    public static void main(String[] args) throws Exception {
        try (Socket s = new Socket(args[0], 7000)) {
            s.getOutputStream().write("ping\n".getBytes());
            System.out.println("got " + new BufferedReader(new InputStreamReader(s.getInputStream())).readLine());
        }
    }
}
