import java.util.function.Supplier;

/** Two threads come to one lambda expression for the first time: one links it, and the other uses what is linked. */
public class LinkedByAnother {
    static void go(String name) {
        Supplier<String> of = () -> name + " has it";
        System.out.println(of.get());
    }

    public static void main(String[] args) throws Exception {
        Supplier<String> first = () -> args.length + ""; // of the same shape: the JDK's classes for it are there
        first.get();
        Thread a = new Thread(() -> go("a"), "a"), b = new Thread(() -> go("b"), "b");
        a.start();
        b.start();
        a.join();
        b.join();
    }
}
