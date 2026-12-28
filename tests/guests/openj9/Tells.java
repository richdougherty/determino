import java.util.ArrayDeque;
import java.util.concurrent.Callable;

/** What a JVM says of itself, and how it words what a program did wrong. */
public class Tells {
    static class Bad {
        static int x = 1 / Integer.parseInt("0");
    }

    static class Worse {
        static int x;

        static {
            if (x == 0) throw new Error("its own");
        }
    }

    interface Asks {
        int f();
    }

    static class Answers implements Asks {
        public int f() {
            return 1;
        }

        public int second() {
            return 2;
        }

        public int another() {
            return 3;
        }
    }

    static Object nothing;
    static int[] noArray;
    static String text;

    static void say(String what, Callable<Object> c) {
        try {
            System.out.println(what + ": " + c.call());
        } catch (Throwable t) {
            var says = new StringBuilder(what).append(": ");
            for (Throwable x = t; x != null; x = x.getCause()) {
                says.append(x == t ? "" : " <- ").append(x.getClass().getSimpleName()).append(": ").append(x.getMessage());
            }
            System.out.println(says);
        }
    }

    static void copy(Object a, int i, Object b, int j, int n) {
        say("copy " + i + " " + j + " " + n, () -> {
            System.arraycopy(a, i, b, j, n);
            return "done";
        });
    }

    static int deeper() {
        return deeper() + 1;
    }

    public static void main(String[] args) {
        for (String p : new String[] {"java.vm.name", "java.vm.vendor", "java.vm.compressedOopsMode"}) {
            System.out.println(p + " " + System.getProperty(p));
        }
        System.out.println(Thread.currentThread() + " " + Thread.currentThread().threadId() + " " + new Thread().threadId());

        int[] three = new int[3];
        int[] two = new int[2];
        copy(three, 0, two, 0, 3);
        copy(two, 0, three, 0, 3);
        copy(three, -1, two, 0, 1);
        copy(three, 0, two, -2, 1);
        copy(three, 0, two, 0, -3);
        copy(three, 2, two, 0, 2);
        copy(three, 5, two, 6, 0);
        copy(three, 3, two, 7, 0);
        copy(three, Integer.MAX_VALUE, two, 0, 2);
        copy(three, 0, new long[2], 0, 1);
        copy("x", 0, two, 0, 1);
        copy(new Object[] {"a", 1}, 0, new String[2], 0, 2);

        say("int by 0", () -> 1 / two[0]);
        say("rest of a long by 0", () -> 1L % two[0]);
        say("cast", () -> (String) (Object) 1);
        say("cast to an array", () -> (String[]) (Object) three);
        say("cast to an interface", () -> (Asks) (Object) new Object[1][1]);
        say("Class.cast", () -> String.class.cast(1));
        say("store", () -> {
            Object[] o = new String[1];
            o[0] = 1;
            return o;
        });
        say("bad", () -> Bad.x);
        say("bad again", () -> Bad.x);
        say("worse", () -> Worse.x);
        say("worse again", () -> Worse.x);
        say("null text", () -> text.substring(1, 2));
        say("null object", () -> nothing.toString());
        say("null array", () -> noArray[1] = 2);
        say("null returned", () -> System.getProperty("none").length());
        say("index", () -> three[3]);
        say("index below", () -> three[-1]);
        say("size", () -> new int[two[0] - 1]);

        say("notify", () -> {
            new Object().notify();
            return 1;
        });
        say("wait", () -> {
            new Object().wait();
            return 1;
        });
        say("wait too short", () -> {
            new Object().wait(-1);
            return 1;
        });
        say("interrupted sleep", () -> {
            Thread.currentThread().interrupt();
            Thread.sleep(5);
            return 1;
        });
        say("clone", () -> new Object() {
            Object copy() throws Exception {
                return clone();
            }
        }.copy());
        int below = 0;
        for (int i = 0; i < 100; i++) {
            below += new Object().hashCode() < 0 ? 1 : 0;
        }
        System.out.println("hash codes below 0: " + (below > 20 && below < 80));
        var names = new StringBuilder("methods:");
        for (var m : Answers.class.getDeclaredMethods()) {
            names.append(' ').append(m.getName());
        }
        System.out.println(names);
        for (var c : ArrayDeque.class.getDeclaredConstructors()) {
            System.out.println(c);
        }
        try {
            deeper();
        } catch (StackOverflowError e) {
            System.out.println("a trace of more than 1024: " + (e.getStackTrace().length > 1024));
        }
    }
}
