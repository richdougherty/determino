/** A call that needs its class initialized first, and a thread that waits for another in a loop. */
public class ToldOnce {
    static class Foo {
        static {
            setsUp();
        }

        static void bar() {}
    }

    static volatile boolean done;

    static void setsUp() {}

    static void spins() {}

    static void works() {
        done = true;
    }

    public static void main(String[] args) {
        Foo.bar();
        new Thread(ToldOnce::works, "worker").start();
        while (!done) spins();
        System.out.println("over");
    }
}
