import java.util.*;
import java.util.concurrent.*;
import org.apache.curator.framework.*;
import org.apache.curator.framework.recipes.cache.*;
import org.apache.curator.framework.recipes.locks.InterProcessMutex;
import org.apache.curator.retry.RetryOneTime;
import org.apache.curator.test.TestingServer;

/** A ZooKeeper for tests and Curator: a node, a watch by a cache, a lock that two clients want. */
public class Curators {
    public static void main(String[] a) throws Exception {
        System.setProperty("zookeeper.admin.enableServer", "false");
        try (TestingServer z = new TestingServer(); CuratorFramework c = CuratorFrameworkFactory.newClient(z.getConnectString(), new RetryOneTime(100)); CuratorFramework d = CuratorFrameworkFactory.newClient(z.getConnectString(), new RetryOneTime(100))) {
            c.start(); d.start();
            c.create().creatingParentsIfNeeded().forPath("/a/b", "one".getBytes());
            System.out.println(new String(d.getData().forPath("/a/b")));
            BlockingQueue<String> seen = new LinkedBlockingQueue<>();
            CuratorCache k = CuratorCache.build(d, "/a/b");
            k.listenable().addListener((t, before, now) -> seen.add(t + " " + new String(now.getData())));
            k.start();
            System.out.println(seen.take());
            c.setData().forPath("/a/b", "two".getBytes());
            System.out.println(seen.take());
            k.close();
            InterProcessMutex x = new InterProcessMutex(c, "/lock"), y = new InterProcessMutex(d, "/lock");
            x.acquire();
            System.out.println(y.acquire(100, TimeUnit.MILLISECONDS));
            x.release();
            System.out.println(y.acquire(5, TimeUnit.SECONDS));
            y.release();
        }
        System.exit(0);
    }
}
