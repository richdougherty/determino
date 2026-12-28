import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/** One thread reads native memory while another closes the arena that it is of. */
public class Arenas {
    static String a, b;

    public static void main(String[] args) throws Exception {
        Arena arena = Arena.ofShared();
        MemorySegment s = arena.allocate(8);
        s.set(ValueLayout.JAVA_INT, 0, 1);
        a = "" + s.get(ValueLayout.JAVA_INT, 0);
        Thread reads = new Thread(() -> {
            try {
                a = "read " + s.get(ValueLayout.JAVA_INT, 0);
            } catch (IllegalStateException e) {
                a = e.getMessage();
            }
        });
        Thread closes = new Thread(() -> {
            try {
                arena.close();
                b = "closed";
            } catch (IllegalStateException e) {
                b = e.getMessage();
            }
        });
        reads.start();
        closes.start();
        reads.join();
        closes.join();
        System.out.println(a + " | " + b);
    }
}
