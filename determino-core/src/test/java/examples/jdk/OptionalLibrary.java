package examples.jdk;

/**
 * Uses a library if it is there, as commons-logging looks for Log4j: {@code Theirs} stands for the library's class, and
 * {@code Adapter}, which needs it, has a static initialiser of its own.
 */
public final class OptionalLibrary {
    private OptionalLibrary() {}

    /** The library's, which may be missing. */
    public static class Theirs {
        public String name() {
            return "theirs";
        }
    }

    interface Named {
        String name();
    }

    static final class Adapter implements Named {
        Adapter() {}

        private static final Theirs THEIRS = make();

        private static final class Extended extends Theirs {}

        /** To check this method, the JVM must know that an Extended is a Theirs: without it, Adapter doesn't link. */
        private static Theirs make() {
            return new Extended();
        }

        @Override
        public String name() {
            return THEIRS.name();
        }
    }

    private static Named find() throws ReflectiveOperationException {
        return (Named) Class.forName("examples.jdk.OptionalLibrary$Adapter", true, OptionalLibrary.class.getClassLoader())
                .getDeclaredConstructor()
                .newInstance();
    }

    public static String scenario() throws ReflectiveOperationException {
        String first;
        try {
            return find().name();
        } catch (LinkageError e) {
            first = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        try {
            return find().name();
        } catch (LinkageError e) {
            String again = e.getClass().getSimpleName() + ": " + e.getMessage();
            return first + ", " + (again.equals(first) ? "the same again" : again) + ", so ours";
        }
    }
}
