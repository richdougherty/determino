/** Sleeps once, for so many milliseconds. */
public class SleepsOnce {
    public static void main(String[] args) throws Exception {
        Thread.sleep(Long.parseLong(args[0]));
        System.out.println("awake");
    }
}
