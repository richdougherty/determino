package examples;

/** {@code StackWalker.getCallerClass()} from a method, from a class initialiser, and through a lambda. */
public final class CallerClass {
    private CallerClass() {}

    public static final class A {
        public static Class<?> who() {
            return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass();
        }
    }

    public static final class B {
        static final Class<?> AT_INIT = A.who();

        static Class<?> direct() {
            return A.who();
        }
    }

    public static String scenario() {
        java.util.function.Supplier<Class<?>> s = A::who;
        String unretained;
        try {
            StackWalker.getInstance().getCallerClass();
            unretained = "no exception";
        } catch (UnsupportedOperationException e) {
            unretained = "UnsupportedOperationException";
        }
        return B.direct().getSimpleName() + " " + B.AT_INIT.getSimpleName() + " " + s.get().getSimpleName()
                + " " + unretained;
    }
}
