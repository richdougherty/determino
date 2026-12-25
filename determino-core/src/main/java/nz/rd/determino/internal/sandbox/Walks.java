package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

/** Determino's own walks of the stack, on a run's threads: every one goes through {@link #walk}. And the program's, shown. */
public final class Walks {
    private Walks() {}

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private static final StackWalker HIDDEN_TOO = StackWalker.getInstance(
            java.util.Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE, StackWalker.Option.SHOW_HIDDEN_FRAMES));

    /** {@link #walk}, with the frames that a JVM hides: a method handle's own between the methods it calls. */
    static <T> T walkAll(Function<? super Stream<StackWalker.StackFrame>, ? extends T> f) {
        return walk(HIDDEN_TOO, f);
    }

    /**
     * {@link StackWalker#walk} from the caller's frame on, with the classes of the frames. On a stack that the program
     * has all but filled, the walk overflows. On newer JDKs (25, not 21) the walker makes its frames by reflection, and
     * an overflow there comes out as an InternalError with an InvocationTargetException: the program is to see the
     * StackOverflowError itself.
     */
    public static <T> T walk(Function<? super Stream<StackWalker.StackFrame>, ? extends T> f) {
        return walk(WALKER, f);
    }

    private static <T> T walk(StackWalker walker, Function<? super Stream<StackWalker.StackFrame>, ? extends T> f) {
        try {
            return walker.walk(frames -> f.apply(frames.skip(2))); // Without this method's own, and the one above.
        } catch (InternalError e) {
            for (Throwable t = e.getCause(); t != null; t = t.getCause()) {
                if (t instanceof StackOverflowError overflow) {
                    throw overflow;
                }
            }
            throw e;
        }
    }

    /**
     * The frames of a walk of the program's as its JVM would give them, which {@link Threads#throwableFrames} is for a
     * throwable's: without the sandbox's, wherever they are, and an initialiser that the run called by its own name, right
     * above the code that needed the class.
     */
    static List<StackWalker.StackFrame> shown(List<StackWalker.StackFrame> raw) {
        List<StackWalker.StackFrame> out = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            StackWalker.StackFrame frame = raw.get(i);
            if (frame.getMethodName().equals(SiteRewriter.INIT_BODY)) {
                out.add(new Shown(frame));
                while (i + 1 < raw.size() && (ours(raw.get(i + 1)) || ofTheJdk(raw.get(i + 1)))) {
                    i++;
                }
            } else if (!ours(frame)) {
                out.add(frame.getClassName().startsWith(COPY) ? new Shown(frame) : frame);
            }
        }
        // Reflection's at the bottom are the sandbox's call of the program's first method.
        while (!out.isEmpty()
                && ours(raw.get(raw.size() - 1))
                && calling(out.get(out.size() - 1).getClassName())) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    /** The class that called the program's method that asks, whose frame is the first of {@code shown}. */
    static Class<?> caller(List<StackWalker.StackFrame> shown) {
        for (StackWalker.StackFrame frame : shown.subList(1, shown.size())) {
            if (!calling(frame.getClassName())) {
                return frame.getDeclaringClass();
            }
        }
        throw new IllegalCallerException("no caller frame");
    }

    /** Whether a class is of what the JDK calls a method through, by reflection or a handle. */
    private static boolean calling(String c) {
        return c.startsWith("java.lang.reflect.")
                || c.startsWith("jdk.internal.reflect.")
                || c.startsWith("java.lang.invoke.");
    }

    private static final String COPY = "determino.surrogate.";

    private static boolean ours(StackWalker.StackFrame frame) {
        return frame.getClassName().startsWith("nz.rd.determino.")
                || frame.getMethodName().startsWith("$determino$")
                        && !frame.getMethodName().equals(SiteRewriter.INIT_BODY);
    }

    private static boolean ofTheJdk(StackWalker.StackFrame frame) {
        return frame.toStackTraceElement().getModuleName() != null;
    }

    /** A frame under the names that a JVM gives it: of a copy of a JDK class, or an initialiser's body, which the rewriter named. */
    private static final class Shown implements StackWalker.StackFrame {
        private final StackWalker.StackFrame frame;

        Shown(StackWalker.StackFrame frame) {
            this.frame = frame;
        }

        @Override
        public String getClassName() {
            return Threads.FRAMES.name(frame.getClassName());
        }

        @Override
        public String getMethodName() {
            return Threads.FRAMES.method(frame.getMethodName());
        }

        @Override
        public Class<?> getDeclaringClass() {
            return frame.getDeclaringClass();
        }

        @Override
        public MethodType getMethodType() {
            return frame.getMethodType();
        }

        @Override
        public String getDescriptor() {
            return frame.getDescriptor();
        }

        @Override
        public int getByteCodeIndex() {
            return frame.getByteCodeIndex();
        }

        @Override
        public String getFileName() {
            return frame.getFileName();
        }

        @Override
        public int getLineNumber() {
            return frame.getLineNumber();
        }

        @Override
        public boolean isNativeMethod() {
            return frame.isNativeMethod();
        }

        @Override
        public StackTraceElement toStackTraceElement() {
            return new StackTraceElement(getClassName(), getMethodName(), getFileName(), getLineNumber());
        }

        @Override
        public String toString() {
            return toStackTraceElement().toString();
        }
    }
}
