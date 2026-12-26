// flags: ; seconds: 60
import java.io.*; import java.net.*;
/** A server writes five bytes and closes; the client had sent one byte that the server did or didn't read. What does the client then read and write? */
public class CloseUnread {
    public static void main(String[] a) throws Exception {
        for (boolean serverReads : new boolean[] {true, false}) {
            try (ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
                Socket c = new Socket(ss.getInetAddress(), ss.getLocalPort());
                Socket s = ss.accept();
                c.getOutputStream().write(1);
                Thread.sleep(200);
                if (serverReads) s.getInputStream().read();
                s.getOutputStream().write("hello".getBytes());
                s.close();
                Thread.sleep(200);
                StringBuilder sb = new StringBuilder(serverReads ? "server read the byte:   " : "server left it unread:  ");
                try { byte[] b = new byte[16]; int n = c.getInputStream().read(b); sb.append("read ").append(n); }
                catch (IOException e) { sb.append("read threw ").append(e.getMessage()); }
                for (int i = 1; i <= 3; i++) {
                    try { c.getOutputStream().write(2); sb.append("; write ").append(i).append(" ok"); }
                    catch (IOException e) { sb.append("; write ").append(i).append(" threw ").append(e.getMessage()); }
                    Thread.sleep(100);
                }
                System.out.println(sb); c.close();
            }
        }
    }
}
