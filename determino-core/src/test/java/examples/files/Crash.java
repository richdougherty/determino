package examples.files;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import nz.rd.determino.Guest;

/** Guest.powerOff: a host's threads stop, its connections reset, its port frees, its unsynced writes are lost or kept. */
public class Crash {
    static volatile boolean ready;

    public static void main(String[] args) throws Exception {
        Thread server = new Thread(() -> {
            Guest.setHost("n1");
            try (ServerSocket ss = new ServerSocket(7000)) {
                new File("/n1").mkdirs();
                FileOutputStream out = new FileOutputStream("/n1/log");
                out.write("synced|".getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
                out.write("unsynced".getBytes(StandardCharsets.UTF_8));
                ready = true;
                Socket s = ss.accept();
                try {
                    while (true) {
                        Thread.sleep(1000);
                    }
                } finally {
                    System.out.println("finally ran (it must not)");
                }
            } catch (Exception e) {
                System.out.println("server: " + e);
            }
        }, "server");
        server.start();
        while (!ready) {
            Thread.sleep(10);
        }
        Guest.setHost("client");
        Socket c = new Socket("n1", 7000);
        InputStream in = c.getInputStream();
        Thread.sleep(100);
        int killed = Guest.powerOff("n1", "/n1");
        System.out.println("killed=" + killed + " alive=" + server.isAlive());
        try {
            System.out.println("read=" + in.read());
        } catch (java.io.IOException e) {
            System.out.println("read: " + e.getClass().getSimpleName());
        }
        server.join();
        String log = new String(Files.readAllBytes(new File("/n1/log").toPath()), StandardCharsets.UTF_8);
        System.out.println("log ok=" + (log.equals("synced|") || log.equals("synced|unsynced") || log.equals("synced|unsy")));
        Thread restart = new Thread(() -> {
            Guest.setHost("n1");
            try (ServerSocket ss = new ServerSocket(7000)) {
                System.out.println("restarted on 7000");
            } catch (Exception e) {
                System.out.println("restart: " + e);
            }
        }, "restart");
        restart.start();
        restart.join();
    }
}
