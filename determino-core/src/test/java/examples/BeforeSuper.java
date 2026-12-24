package examples;

/** Constructors that use other objects' fields before {@code super(..)}. */
public final class BeforeSuper {
    private BeforeSuper() {}

    static class Box {
        int x;
        int y;
    }

    static class Pair {
        final int first;
        final int second;

        Pair(int first, int second) {
            this.first = first;
            this.second = second;
        }
    }

    static class Read extends Pair {
        Read(Box box) {
            super(box.x, box.y);
        }
    }

    /** Writes another object's fields, one of them of its own class, before it is made itself. */
    static class Wrote extends Pair {
        int z;

        Wrote(Box box, Wrote other) {
            super(box.x = 1, other == null ? 0 : (other.z = 2));
        }
    }

    /** A captured variable, stored before {@code super(name)}: a call that determino gives one argument more. */
    public static String group() {
        String captured = new String("captured");
        ThreadGroup group = new ThreadGroup("group") {
            @Override
            public String toString() {
                return getName() + " " + captured;
            }
        };
        return group.toString();
    }

    /** A thread reads what it has just written. */
    public static String own() {
        Box box = new Box();
        box.x = 1;
        box.y = 2;
        Read read = new Read(box);
        return read.first + " " + read.second;
    }

    /** One thread writes x, then y; another reads x, then y. */
    public static String reads() throws InterruptedException {
        Box box = new Box();
        String[] saw = new String[1];
        Thread writer = new Thread(() -> {
            box.x = 1;
            box.y = 1;
        });
        Thread reader = new Thread(() -> {
            Read read = new Read(box);
            saw[0] = read.first + " " + read.second;
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return saw[0];
    }

    /** One thread writes x of a box, then z of a Wrote; another reads z, then x. */
    public static String writes() throws InterruptedException {
        Box box = new Box();
        Wrote other = new Wrote(new Box(), null);
        String[] saw = new String[1];
        Thread writer = new Thread(() -> new Wrote(box, other));
        Thread reader = new Thread(() -> {
            int z = other.z;
            saw[0] = z + " " + box.x;
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return saw[0];
    }
}
