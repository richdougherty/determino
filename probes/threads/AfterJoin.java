// flags: ; seconds: 120
import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/** What still shows a thread just after {@code join()} has returned: the JVM's beans, its group, and on Linux the system. */
public class AfterJoin {
    public static void main(String[] args) throws Exception {
        ThreadMXBean beans = ManagementFactory.getThreadMXBean();
        File tasks = new File("/proc/self/task"), self = new File("/proc/thread-self");
        boolean linux = self.exists();
        int n = 5000, system = 0, count = 0, info = 0, group = 0, state = 0;
        for (int i = 0; i < 200; i++) {
            Thread t = new Thread(() -> {});
            t.start();
            t.join();
        }
        Thread.sleep(500);
        int countBefore = beans.getThreadCount(), groupBefore = Thread.activeCount();
        for (int i = 0; i < n; i++) {
            String[] id = new String[1];
            Thread t = new Thread(() -> {
                try {
                    id[0] = linux ? self.getCanonicalFile().getName() : null;
                } catch (java.io.IOException e) {
                    id[0] = null;
                }
            });
            t.start();
            t.join();
            system += id[0] != null && new File(tasks, id[0]).exists() ? 1 : 0;
            count += beans.getThreadCount() != countBefore ? 1 : 0;
            info += beans.getThreadInfo(t.threadId()) != null ? 1 : 0;
            group += Thread.activeCount() != groupBefore ? 1 : 0;
            state += t.getState() != Thread.State.TERMINATED ? 1 : 0;
        }
        System.out.println("of " + n + " threads, just after join():");
        System.out.println("the system still has it: " + (linux ? "" + system : "not looked at"));
        System.out.println("ThreadMXBean.getThreadCount() differs: " + count);
        System.out.println("ThreadMXBean.getThreadInfo() has it: " + info);
        System.out.println("Thread.activeCount() differs: " + group);
        System.out.println("its state isn't TERMINATED: " + state);
    }
}
