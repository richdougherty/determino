package examples.threads;

/** Two threads make one each: which got the lower number. */
public class UnnamedThreads {
    public static String names() throws InterruptedException {
        String[] name = new String[2];
        both(() -> name[0] = new Thread(() -> {}).getName(), () -> name[1] = new Thread(() -> {}).getName());
        return name[0].compareTo(name[1]) < 0 ? "in order" : "the other way";
    }

    public static String ids() throws InterruptedException {
        long[] id = new long[2];
        both(() -> id[0] = new Thread(() -> {}, "a").threadId(), () -> id[1] = new Thread(() -> {}, "b").threadId());
        return id[0] < id[1] ? "in order" : "the other way";
    }

    private static void both(Runnable one, Runnable other) throws InterruptedException {
        Thread t = new Thread(one, "t");
        Thread u = new Thread(other, "u");
        t.start();
        u.start();
        t.join();
        u.join();
    }
}
