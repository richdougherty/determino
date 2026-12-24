package examples.jdk;
import java.util.*; import java.util.concurrent.atomic.AtomicInteger;
public class TimerSchedule {
    public static void main(String[] a) throws Exception {
        Timer timer = new Timer("t", true); AtomicInteger runs = new AtomicInteger(); StringBuilder sb = new StringBuilder(); long t0 = System.nanoTime();
        TimerTask task = new TimerTask() { public void run() { runs.incrementAndGet(); sb.append((System.nanoTime() - t0) / 1_000_000).append(','); } };
        timer.scheduleAtFixedRate(task, 10, 10); Thread.sleep(55); timer.cancel();
        System.out.println("runs=" + runs + " at=" + sb);
    }
}
