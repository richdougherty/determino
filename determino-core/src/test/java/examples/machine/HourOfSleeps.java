package examples.machine;
public class HourOfSleeps {
    public static void main(String[] a) throws Exception {
        long t0 = System.nanoTime();
        while (System.nanoTime() - t0 < 3_600_000_000_000L) { Thread.sleep(1000); }
        System.out.println("an hour passed");
    }
}
