package examples.machine;
import java.io.*;
import java.net.*;
public class LoopbackEcho {
    public static void main(String[] a) throws Exception {
        try (ServerSocket ss = new ServerSocket(0)) {
            int port = ss.getLocalPort();
            Thread srv = new Thread(() -> { try (Socket s = ss.accept()) { BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream())); PrintWriter w = new PrintWriter(s.getOutputStream(), true); String l; while ((l = r.readLine()) != null) w.println("echo:" + l); } catch (Exception e) {} });
            srv.start();
            try (Socket c = new Socket("localhost", port)) {
                PrintWriter w = new PrintWriter(c.getOutputStream(), true); BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()));
                w.println("hi"); w.println("again");
                System.out.println(r.readLine() + " " + r.readLine() + " port=" + (port > 0) + " local=" + c.getLocalAddress().isLoopbackAddress());
            }
            srv.join();
        }
    }
}
