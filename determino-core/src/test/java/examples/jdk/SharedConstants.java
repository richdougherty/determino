package examples.jdk;

/** Two threads that call methods of one object which nothing changes, for a run that treats its class NOT_THREAD_SAFE. */
public class SharedConstants {
    /** Final fields of plain values alone: no code can change it. */
    enum Key {
        FETCH(1, "fetch", Kind.READ);

        private final int id;
        private final String text;
        private final Kind kind;

        Key(int id, String text, Kind kind) {
            this.id = id;
            this.text = text;
            this.kind = kind;
        }

        String text() {
            return kind.name() + text;
        }

        int id() {
            return id;
        }
    }

    enum Kind {
        READ
    }

    /** An array, which its methods could change, though they don't. */
    enum Table {
        FETCH(1, 2);

        private final int[] versions;

        Table(int... versions) {
            this.versions = versions;
        }

        int first() {
            return versions[0];
        }

        int last() {
            return versions[versions.length - 1];
        }
    }

    private static String both(Runnable one, Runnable other) throws InterruptedException {
        Thread a = new Thread(one, "a"), b = new Thread(other, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return "read";
    }

    public static String values() throws InterruptedException {
        return both(() -> Key.FETCH.text(), () -> Key.FETCH.id());
    }

    public static String array() throws InterruptedException {
        return both(() -> Table.FETCH.first(), () -> Table.FETCH.last());
    }
}
