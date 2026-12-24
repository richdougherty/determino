package examples.security;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** TLS sockets: a server and a client on two hosts, a line each way, as a program written for real sockets does. */
public class TlsSockets {
    /** The protocol, what each side read, and the client's cipher suite; {@code layered}: TLS over a plain socket. */
    public static String echo(byte[] p12, String protocol, boolean layered) throws Exception {
        SSLContext ctx = Tls.context(p12);
        String[] got = new String[1];
        nz.rd.determino.Guest.setHost("server");
        SSLServerSocket listener = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(8443);
        listener.setEnabledProtocols(new String[] {protocol});
        Thread server = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) listener.accept()) {
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                got[0] = in.readLine();
                OutputStream out = s.getOutputStream();
                out.write(("echo " + got[0] + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (Exception e) {
                got[0] = "server: " + e;
            }
        }, "server");
        server.start();
        nz.rd.determino.Guest.setHost("client");
        SSLSocketFactory factory = ctx.getSocketFactory();
        SSLSocket s = layered
                ? (SSLSocket) factory.createSocket(new java.net.Socket("server", 8443), "server", 8443, true)
                : (SSLSocket) factory.createSocket("server", 8443);
        s.setEnabledProtocols(new String[] {protocol});
        s.getOutputStream().write("hello\n".getBytes(StandardCharsets.UTF_8));
        String reply = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
        String suite = s.getSession().getCipherSuite();
        String proto = s.getSession().getProtocol();
        s.close();
        server.join();
        listener.close();
        return proto + " server read " + got[0] + ", client read " + reply + " (" + suite + ")";
    }

    /**
     * A client with two threads, one reading and one writing, whose handshake is still waiting for the server when
     * the second gets there: as SSLSocketImpl's handshakeLock has it, the second waits for the first's handshake.
     */
    public static String twoThreads(byte[] p12) throws Exception {
        SSLContext ctx = Tls.context(p12);
        String[] got = new String[1];
        nz.rd.determino.Guest.setHost("server");
        SSLServerSocket listener = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket(8443);
        Thread server = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) listener.accept()) { // Late: the client's handshake waits for it.
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                String line = in.readLine();
                OutputStream out = s.getOutputStream();
                out.write(("echo " + line + "\n").getBytes(StandardCharsets.UTF_8));
                out.write("again\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                got[0] = line;
            } catch (Exception e) {
                got[0] = "server: " + e;
            }
        }, "server");
        server.start();
        Thread.sleep(50);
        nz.rd.determino.Guest.setHost("client");
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket("server", 8443);
        String[] read = new String[2];
        Thread reader = new Thread(() -> {
            try {
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                read[0] = in.readLine();
                read[1] = in.readLine();
            } catch (Exception e) {
                read[0] = "reader: " + e;
            }
        }, "reader");
        reader.start();
        Thread.sleep(10); // The reader is in its handshake, waiting for the server, when main writes.
        s.getOutputStream().write("hello\n".getBytes(StandardCharsets.UTF_8));
        reader.join();
        server.join();
        listener.close();
        return "read " + read[0] + " | " + read[1] + ", server " + got[0];
    }

    /** The default factories: a new one at each call, with what the JDK supports (some libraries only ask that). */
    public static String defaultFactories() {
        SSLSocketFactory sockets = (SSLSocketFactory) SSLSocketFactory.getDefault();
        javax.net.ssl.SSLServerSocketFactory servers =
                (javax.net.ssl.SSLServerSocketFactory) javax.net.ssl.SSLServerSocketFactory.getDefault();
        return (sockets == SSLSocketFactory.getDefault()) + " " + (servers == javax.net.ssl.SSLServerSocketFactory.getDefault())
                + " " + String.join(",", sockets.getSupportedCipherSuites())
                + " " + String.join(",", servers.getDefaultCipherSuites());
    }
}
