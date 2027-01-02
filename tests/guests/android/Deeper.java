/** A walk of a stack of another depth each time, and an exception from there whose trace is read: no two are the same whole stack. */
public class Deeper {
    static int seen;

    /** Not a call in the last place, which OpenJ9's compiler turns into a loop: the frames are gone then. */
    static int down(int depth) {
        if (depth > 0) {
            return 1 + down(depth - 1);
        }
        seen += StackWalker.getInstance().walk(frames -> (int) frames.count());
        throw new IllegalStateException("at the bottom");
    }

    public static void main(String[] args) {
        for (int round = 1; round <= 300; round++) {
            try {
                down(round);
            } catch (IllegalStateException e) {
                seen += e.getStackTrace().length;
            }
            if (round % 100 == 0) {
                System.out.println(round + " rounds, " + seen + " elements");
            }
        }
    }
}
