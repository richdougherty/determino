/** Takes objects until one's identity hash ends in 0000, as a program does that looks for one of 16 slots. */
public class Slots {
    static Object kept;

    static int tries(int beside) {
        for (int tries = 1; tries <= 1000; tries++) {
            // So that the objects that are asked are evenly apart, each time by another distance.
            for (int i = 0; i < beside; i++) {
                kept = new Object();
            }
            if ((System.identityHashCode(new Object()) & 15) == 0) {
                return tries;
            }
        }
        return -1;
    }

    public static void main(String[] args) {
        int most = 0;
        for (int beside = 0; beside < 64; beside++) {
            // Not from where the last one was found.
            kept = new Object();
            int tries = tries(beside);
            most = tries < 0 ? 1000 : Math.max(most, tries);
        }
        System.out.println(most < 200 ? "always soon" : "not within " + most);
    }
}
