package examples.juc;

import java.util.concurrent.locks.StampedLock;

/**
 * The {@code StampedLock} documentation's {@code Point}: moves under the write lock, distance read
 * optimistically. Every move keeps {@code x == y}, so a consistent read always sees them equal.
 */
public final class StampedPoint {
    public enum Bug {
        NONE,
        /** An optimistic read that never validates its stamp: can see x from one move and y from another. */
        NO_VALIDATE,
        /** Validates before reading the fields rather than after. */
        VALIDATE_FIRST
    }

    private final StampedLock sl = new StampedLock();
    private int x;
    private int y;

    void move(int d) {
        long stamp = sl.writeLock();
        try {
            x += d;
            y += d;
        } finally {
            sl.unlockWrite(stamp);
        }
    }

    String read(Bug bug) {
        long stamp = sl.tryOptimisticRead();
        int cx;
        int cy;
        if (bug == Bug.VALIDATE_FIRST) {
            boolean valid = sl.validate(stamp);
            cx = x;
            cy = y;
            if (valid) {
                return cx + "," + cy;
            }
        } else {
            cx = x;
            cy = y;
            if (bug == Bug.NO_VALIDATE || sl.validate(stamp)) {
                return cx + "," + cy;
            }
        }
        stamp = sl.readLock();
        try {
            return x + "," + y;
        } finally {
            sl.unlockRead(stamp);
        }
    }

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        StampedPoint p = new StampedPoint();
        String[] reads = new String[3];
        Thread mover = new Thread(() -> {
            for (int i = 0; i < 3; i++) {
                p.move(1);
            }
        }, "mover");
        Thread reader = new Thread(() -> {
            for (int i = 0; i < reads.length; i++) {
                reads[i] = p.read(b);
            }
        }, "reader");
        mover.start();
        reader.start();
        mover.join();
        reader.join();
        for (String r : reads) {
            String[] xy = r.split(",");
            if (!xy[0].equals(xy[1])) {
                return "torn " + r;
            }
        }
        return "ok";
    }
}
