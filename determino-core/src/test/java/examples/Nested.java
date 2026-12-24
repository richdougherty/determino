package examples;

/** A thread "t" that steps inside a nested class's method: for {@code ScriptTest}'s nested-class names. */
public class Nested {
    static class Box {
        int x;

        void bump() {
            x++;
        }
    }

    public static String main() throws InterruptedException {
        Box box = new Box();
        Thread t = new Thread(box::bump, "t");
        t.start();
        t.join();
        return "x " + box.x;
    }
}
