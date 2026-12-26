/** Sleeps for a millisecond so many times; without end if that is below zero. */
public class Naps {
    public static void main(String[] args) throws Exception {
        for (long n = Long.parseLong(args[0]); n != 0; n--) Thread.sleep(1);
        System.out.println("awake");
    }
}
