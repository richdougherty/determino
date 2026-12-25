package probe.life;

import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** StackWalker, by the conditions of its javadoc, and loggers, which find their caller by it: one line for each thing. */
public class Walks {
    private interface Cell {
        Object run() throws Throwable;
    }

    private static final StackWalker W = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final StackWalker P = StackWalker.getInstance();
    private static final StringBuilder out = new StringBuilder();

    private static void line(String name, Cell cell) {
        Object said;
        try {
            said = cell.run();
        } catch (Throwable e) {
            said = e;
        }
        out.append(name).append(" -> ").append(said).append('\n');
    }

    private static class Other {
        Other() {
            line("in a constructor", () -> W.walk(s -> s.filter(f -> f.getDeclaringClass() == Other.class).map(Object::toString).toList()));
        }

        static Object call(Cell r) throws Throwable {
            return r.run();
        }
    }

    private static Object deep(int n, Cell r) throws Throwable {
        return n == 0 ? r.run() : deep(n - 1, r);
    }

    static Object names() {
        return W.walk(s -> s.limit(3).map(f -> f.getClassName() + "." + f.getMethodName()).toList());
    }

    /** With reflection's frames; which of its two ways to call a method the JDK took is left out. */
    static Object names2() {
        return StackWalker.getInstance(StackWalker.Option.SHOW_REFLECT_FRAMES)
                .walk(s -> s.limit(4).map(f -> f.getClassName().replace("$NativeAccessor", "") + "." + f.getMethodName()).toList());
    }

    public static Object all() {
        out.setLength(0);
        line("caller", () -> Other.call(() -> W.getCallerClass()));
        line("caller refused", () -> P.getCallerClass());
        line("names", () -> W.walk(s -> s.map(f -> f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber()).filter(x -> x.contains("Walks") && !x.contains(".main:")).limit(5).toList()));
        line("frame", () -> {
            var f = W.walk(s -> s.findFirst()).get();
            return f + " " + f.getFileName() + " " + f.isNativeMethod() + " " + f.getMethodType() + " " + f.getDescriptor() + " " + f.toStackTraceElement() + " " + f.getDeclaringClass();
        });
        line("class refused", () -> P.walk(s -> s.findFirst()).get().getDeclaringClass());
        line("type refused", () -> P.walk(s -> s.findFirst()).get().getMethodType());
        line("descriptor", () -> P.walk(s -> s.findFirst()).get().getDescriptor());
        line("deep", () -> deep(100, () -> W.walk(s -> s.filter(f -> f.getMethodName().equals("deep")).count())));
        line("forEach", () -> {
            int[] n = new int[1];
            deep(40, () -> {
                W.forEach(f -> {
                    if (f.getMethodName().equals("deep")) n[0]++;
                });
                return 0;
            });
            return n[0];
        });
        line("skip", () -> deep(20, () -> W.walk(s -> s.skip(12).findFirst()).get().getMethodName()));
        line("estimate", () -> deep(30, () -> StackWalker.getInstance(Set.of(), 100).walk(s -> s.filter(f -> f.getMethodName().equals("deep")).count())));
        line("estimate 0", () -> StackWalker.getInstance(Set.of(), 0));
        line("after", () -> W.walk(s -> s).count());
        line("null", () -> W.walk(null));
        line("thrown", () -> W.walk(s -> {
            throw new IllegalStateException("x");
        }));
        line("within", () -> W.walk(s -> W.walk(z -> z.count()) > 3));
        line("reflected", () -> {
            var m = Walks.class.getDeclaredMethod("names");
            return m.invoke(null);
        });
        line("reflected shown", () -> {
            var m = Walks.class.getDeclaredMethod("names2");
            return m.invoke(null);
        });
        new Other();
        line("thread", () -> {
            Object[] o = new Object[1];
            Thread t = new Thread(() -> o[0] = W.walk(s -> s.map(f -> f.getMethodName()).toList()));
            t.start();
            t.join();
            return o[0];
        });
        line("logger", () -> {
            Logger l = Logger.getLogger("a.b");
            l.setUseParentHandlers(false);
            String[] s = new String[1];
            l.addHandler(new Handler() {
                public void publish(LogRecord r) {
                    s[0] = r.getSourceClassName() + " " + r.getSourceMethodName() + " " + r.getMessage() + " " + r.getLevel();
                }
                public void flush() { } public void close() { }
            });
            l.info("hello");
            l.fine("not");
            return s[0] + l.isLoggable(Level.FINE);
        });
        line("system logger", () -> {
            var l = System.getLogger("x.y");
            l.log(System.Logger.Level.DEBUG, "unseen");
            return l.getName() + l.isLoggable(System.Logger.Level.INFO);
        });
        return out.toString();
    }
}
