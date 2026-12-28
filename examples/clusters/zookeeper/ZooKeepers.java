import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.zookeeper.*;
import org.apache.zookeeper.server.*;
import org.apache.zookeeper.server.quorum.*;

/** give:N servers m0..; the machine after them, or m0 itself if N is 0, is the client. */
public class ZooKeepers {
    /** Writes 1, 2, ...; what was confirmed has to be there from then on. */
    static void client(String where) throws Exception {
        CountDownLatch up = new CountDownLatch(1);
        ZooKeeper z = new ZooKeeper(where, 30000, e -> {
            System.out.println("event " + e.getState());
            if (e.getState() == Watcher.Event.KeeperState.SyncConnected) up.countDown();
        });
        up.await();
        int sure = 0;
        for (int i = 1; i <= 12; i++) {
            try {
                if (z.exists("/a", false) == null) z.create("/a", ("" + i).getBytes(), ZooDefs.Ids.OPEN_ACL_UNSAFE, CreateMode.PERSISTENT);
                else z.setData("/a", ("" + i).getBytes(), -1);
                sure = i;
                System.out.println("wrote " + i);
            } catch (KeeperException e) {
                System.out.println("not sure of " + i + ": " + e.code());
            }
            try {
                z.sync("/a", (rc, p, c) -> {}, null);
                int there = Integer.parseInt(new String(z.getData("/a", false, null)));
                System.out.println("there is " + there + (there >= sure ? "" : " LOST"));
            } catch (KeeperException e) {
                System.out.println("can't read: " + e.code());
            }
            Thread.sleep(1000);
        }
        z.close();
        System.out.println("over");
    }

    public static void main(String[] a) throws Throwable {
        try { run(a); } catch (Throwable t) { t.printStackTrace(); }
    }

    static void run(String[] a) throws Exception {
        int n = Integer.parseInt(a[0]);
        Path dir = Files.createDirectories(Path.of(a.length > 1 ? a[1] : "/data"));
        System.setProperty("zookeeper.admin.enableServer", "false");
        System.setProperty("zookeeper.jmx.log4j.disable", "true");
        if (n == 0) {
            ZooKeeperServer s = new ZooKeeperServer(dir.toFile(), dir.toFile(), 2000);
            ServerCnxnFactory f = ServerCnxnFactory.createFactory(new InetSocketAddress("127.0.0.1", 0), 10);
            f.startup(s);
            client("127.0.0.1:" + f.getLocalPort());
            f.shutdown();
            System.out.println("over");
            return;
        }
        int me = Integer.parseInt(InetAddress.getLocalHost().getHostName().substring(1));
        if (me == n) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < n; i++) b.append(i > 0 ? "," : "").append("m" + i + ":2181");
            client(b.toString());
            return;
        }
        StringBuilder c = new StringBuilder("tickTime=2000\ninitLimit=10\nsyncLimit=5\ndataDir=" + dir + "\nclientPort=2181\nadmin.enableServer=false\n");
        for (int i = 0; i < n; i++) c.append("server." + (i + 1) + "=m" + i + ":2888:3888\n");
        Files.writeString(dir.resolve("myid"), "" + (me + 1));
        Files.writeString(dir.resolve("zoo.cfg"), c);
        System.out.println("server " + me);
        QuorumPeerMain.main(new String[] {dir.resolve("zoo.cfg").toString()});
    }
}
