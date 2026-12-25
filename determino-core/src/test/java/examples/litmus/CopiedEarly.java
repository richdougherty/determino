package examples.litmus;

/**
 * Each of two threads stores in one field what it read in the other, by way of something else. The 1 that some store in the
 * program would make is never made, so no thread may read it.
 */
public final class CopiedEarly {
    private CopiedEarly() {}

    static final class Shared {
        int x;
        int y;
        int a;
        int b;
        int c;
        int d;
    }

    private static void run(Runnable one, Runnable two) throws InterruptedException {
        Thread t1 = new Thread(one), t2 = new Thread(two);
        t1.start();
        t2.start();
        t1.join();
        t2.join();
    }

    /** By way of a field of its own. */
    public static String throughAField() throws InterruptedException {
        Shared s = new Shared();
        run(
                () -> {
                    s.a = s.y;
                    s.x = s.a;
                },
                () -> {
                    s.b = s.x;
                    s.y = s.b;
                    never(s);
                });
        return s.a + " " + s.b;
    }

    /** The field is read twice, and the second read is what is stored. */
    public static String fromASecondRead() throws InterruptedException {
        Shared s = new Shared();
        run(
                () -> {
                    int first = s.y;
                    int second = s.y;
                    s.x = second;
                    s.a = first;
                },
                () -> {
                    int first = s.x;
                    int second = s.x;
                    s.y = second;
                    s.b = first;
                    never(s);
                });
        return s.a + " " + s.b;
    }

    /** By way of a field of its own that is read twice, and then another. */
    public static String throughTwoFields() throws InterruptedException {
        Shared s = new Shared();
        run(
                () -> {
                    s.a = s.y;
                    int first = s.a;
                    int second = s.a;
                    s.c = second;
                    s.x = s.c;
                },
                () -> {
                    s.b = s.x;
                    int first = s.b;
                    int second = s.b;
                    s.d = second;
                    s.y = s.d;
                    never(s);
                });
        return s.a + " " + s.b;
    }

    /** As {@link #throughAField}, but each stores the 1 itself: both may read it. */
    public static String notCopied() throws InterruptedException {
        Shared s = new Shared();
        run(
                () -> {
                    s.a = s.y;
                    int kept = s.a;
                    s.x = 1;
                    s.c = kept;
                },
                () -> {
                    s.b = s.x;
                    int kept = s.b;
                    s.y = 1;
                    s.d = kept;
                });
        return s.c + " " + s.d;
    }

    private static void never(Shared s) {
        if (s.b == 7) {
            s.x = 1;
            s.y = 1;
        }
    }
}
