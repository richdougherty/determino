package nz.rd.determino.jdi;

/** The program {@link JdiDriverTest} steers: two threads increment a plain field, so an increment can be lost. */
public class JdiTarget {
    static int counter;

    static int add(int by) {
        int seen = counter;
        counter = seen + by; // line 9: JdiDriverTest holds a thread here, with "seen" read
        return seen + by;
    }

    public static void main(String[] args) throws Exception {
        Thread a = new Thread(() -> add(1), "A");
        Thread b = new Thread(() -> add(10), "B");
        a.start();
        a.join(50); // left alone, A is long done before B starts
        b.start();
        a.join();
        b.join();
        System.out.println("counter=" + counter);
    }
}
