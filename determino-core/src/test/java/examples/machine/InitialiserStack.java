package examples.machine;

import java.util.Arrays;

/** What a static initialiser's stack is to the program: {@code <clinit>}, and under it the code that needed the class. */
public class InitialiserStack {
    static class Outer {
        static final int VALUE = Inner.value();
    }

    static class Inner {
        static {
            print("thread", Thread.currentThread().getStackTrace());
            print("throwable", new Exception().getStackTrace());
        }

        static int value() {
            return 1;
        }
    }

    interface Constant {
        Object MADE = print("interface", new Exception().getStackTrace());
    }

    static class Fails {
        static {
            if (true) {
                throw new IllegalStateException("fails");
            }
        }

        static void use() {}
    }

    private static Object print(String what, StackTraceElement[] stack) {
        System.out.println(what + ": "
                + Arrays.stream(stack)
                        .filter(f -> f.getClassName().startsWith("examples.") || f.getClassName().contains("determino"))
                        .map(f -> f.getClassName().replaceAll(".*[.$]", "") + "." + f.getMethodName())
                        .toList());
        return stack;
    }

    private static void needsThem() {
        System.out.println(Outer.VALUE + " " + (Constant.MADE != null));
        try {
            Fails.use();
        } catch (ExceptionInInitializerError e) {
            print("error", e.getStackTrace());
            print("cause", e.getCause().getStackTrace());
        }
    }

    public static void main(String[] args) {
        needsThem();
    }
}
