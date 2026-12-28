/**
 * What the JVM's quick compiler makes of a thread's own store and a load after it. If `one` gives 11, it found v = 1, and
 * then its own old value of a, though the other thread wrote a = 2 before v = 1: Java doesn't allow that.
 */
public class Quick {
    int a;
    long wide;
    Object o;
    volatile int w, v;
    static int seen;

    static int one(Quick q) {
        q.a = 1;
        q.w = 1;
        int t = q.v;
        return t * 10 + q.a;
    }

    static void two(Quick q) {
        q.a = 2;
        q.v = 1;
    }

    /** The other object may be the same one. */
    static int aliased(Quick q, Quick r) {
        q.a = 3;
        r.a = 4;
        return q.a;
    }

    static int called(Quick q) {
        q.a = 5;
        locks(q);
        return q.a;
    }

    static synchronized void locks(Quick q) {
        q.a = 2;
    }

    int v() {
        return v;
    }

    void a(long before, int a) {
        this.a = a;
        wide = before;
    }

    /** Methods that are taken in, on an object of this class or of one below it, or on none. */
    static long taken(Quick q) {
        try {
            q.a(5, 12);
            return q.a + q.v() + q.wide * 100;
        } catch (NullPointerException e) {
            return e.getStackTrace()[0].getLineNumber();
        }
    }

    static class Below extends Quick {
        void a(long before, int a) {
            super.a(before + 1, a + 1);
        }

        int v() {
            return 1000;
        }
    }

    static Quick last;

    /** An object is everybody's before its field gets a zero, which its maker thinks is there. */
    static int made() {
        Quick q = new Quick();
        last = q;
        int t = q.v;
        q.a = 0;
        return t;
    }

    /** That is so no more for one that another object holds. */
    static int held(Quick by) {
        Quick q = new Quick();
        by.o = q;
        int t = q.v;
        q.a = 0;
        return t;
    }

    static int locked(Quick q) {
        q.a = 6;
        synchronized (q) {
            return q.a;
        }
    }

    /** The load can be come to without the store. */
    static int joined(Quick q, boolean stores) {
        if (stores) {
            q.a = 7;
        }
        return q.a;
    }

    /** Another object is in the local by then. */
    static int changed(Quick q, Quick r) {
        q.a = 8;
        q = r;
        return q.a;
    }

    static String kinds(Quick q, int sum) {
        q.wide = 1L << 40;
        q.o = "text";
        q.w = 9;
        String s = q.wide + " " + q.o;
        for (int i = 0; i < 3; i++) {
            q.a = i;
            sum += q.a + q.v;
        }
        try {
            q.a = 10;
            Quick none = sum > 0 ? null : q;
            none.a = 11;
        } catch (NullPointerException e) {
            sum += q.a + e.getStackTrace()[0].getLineNumber();
        }
        return s + " " + sum;
    }

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < 2; i++) {
            Quick q = new Quick(), r = new Quick();
            System.out.println(one(q) + " " + aliased(q, q) + " " + aliased(q, r) + " " + called(q) + " " + locked(q) + " "
                    + joined(r, false) + " " + joined(r, true) + " " + changed(q, r) + " " + kinds(q, i) + " " + taken(q) + " " + made() + " "
                    + held(q));
            // The class below is there only in the second round.
            System.out.println(i == 0 ? "" : taken(new Below()) + " " + taken(null));
        }
        Quick q = new Quick();
        Thread other = new Thread(() -> two(q));
        other.start();
        seen = one(q);
        other.join();
        System.out.println(seen);
        last = null;
        Thread writer = new Thread(() -> {
            if (last != null) {
                two(last);
            }
        });
        writer.start();
        int t = made();
        writer.join();
        System.out.println(t + " " + last.a);
    }
}
