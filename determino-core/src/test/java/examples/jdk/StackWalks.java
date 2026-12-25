package examples.jdk;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** What a {@code StackWalker} shows a program of its own stack. */
public final class StackWalks {
    private StackWalks() {}

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** The frames, from the caller's on. */
    private static String frames() {
        return WALKER.walk(s -> s.skip(1)
                .map(f -> f.getDeclaringClass().getSimpleName() + "." + f.getMethodName())
                .map(f -> f.replaceAll("\\$+\\d+(/0x\\w+)?$", "")) // A lambda's number.
                .collect(Collectors.joining(" ")));
    }

    static final class Initialised {
        static final String FRAMES = frames();
    }

    /** On a thread of the program's: its own frames, the JDK's that it came through, and the thread's own. */
    public static String onAThread() throws InterruptedException {
        Map<String, String> found = new TreeMap<>();
        Thread t = new Thread(() -> {
            found.put("here", frames());
            found.put("in an initialiser", Initialised.FRAMES);
            new ConcurrentHashMap<String, String>().computeIfAbsent("in a map", key -> {
                found.put(key, frames());
                return key;
            });
            StringBuilder all = new StringBuilder();
            StackWalker.getInstance().forEach(f -> all.append(f.toStackTraceElement()).append(' '));
            found.put("each", all.toString().replaceAll("\\$\\d+", ""));
            found.put("caller", caller().getSimpleName());
        });
        t.start();
        t.join();
        return found.toString();
    }

    private static Class<?> caller() {
        return WALKER.getCallerClass();
    }

    /** From the program's first method: nothing is below it. */
    public static String fromTheFirst() {
        String caller;
        try {
            caller = WALKER.getCallerClass().getName();
        } catch (IllegalCallerException e) {
            caller = e.getMessage();
        }
        long all = StackWalker.getInstance(StackWalker.Option.SHOW_HIDDEN_FRAMES).walk(Stream::count);
        return frames() + ", " + caller + ", " + all;
    }
}
