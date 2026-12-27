/** Waits without letting go of the processor, for a millisecond of its clock. */
public class Spins {
    public static void main(String[] args) {
        long end = System.nanoTime() + 1_000_000;
        int turns = 0;
        while (System.nanoTime() - end < 0) {
            turns++;
        }
        System.out.println(turns);
    }
}
