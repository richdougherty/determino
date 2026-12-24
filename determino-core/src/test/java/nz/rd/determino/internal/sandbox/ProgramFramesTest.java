package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * A thread's stack as the program sees it ({@code Thread.getStackTrace} of a run's thread, {@link Threads#programFrames}):
 * which frames named for JDK classes are the host's and which the run's copies'.
 */
class ProgramFramesTest {
    /** The run has copies of these (by internal name). */
    private static final Set<String> COPIES = Set.of(
            "java/util/concurrent/locks/LockSupport",
            "java/util/concurrent/LinkedBlockingQueue",
            "java/util/concurrent/ThreadPoolExecutor");

    @SuppressWarnings("deprecation")
    private static StackTraceElement frame(String module, String className, String method) {
        return new StackTraceElement(null, module, null, className, method, null, -1);
    }

    private static List<String> seen(StackTraceElement... raw) {
        return Threads.programFrames(raw, COPIES::contains).stream()
                .map(f -> f.getClassName() + "." + f.getMethodName())
                .toList();
    }

    /**
     * The host's JDK code on top, where the engine parks the thread, is the host's even where the run has a copy of
     * the class and the frame under it isn't the sandbox's: the JDK's own classes are in their modules, a copy is in
     * none. It was told by the frame under it alone, so a host frame of a copied class over another host frame was
     * taken for the program's.
     */
    @Test
    void theHostsJdkFramesOnTopAreNotTheProgramsWhateverIsUnderThem() {
        assertEquals(
                List.of("examples.Main.main"),
                seen(
                        frame("java.base", "jdk.internal.misc.Unsafe", "park"),
                        frame("java.base", "java.util.concurrent.locks.LockSupport", "park"),
                        frame("java.base", "java.util.concurrent.locks.LockSupport", "parkNanos"),
                        frame(null, "nz.rd.determino.internal.engine.Engine", "park"),
                        frame(null, "examples.Main", "main"),
                        frame("java.base", "java.lang.reflect.Method", "invoke"),
                        frame(null, "nz.rd.determino.internal.sandbox.Nodes", "invokeStatic")));
    }

    /** A copy's frames under the sandbox's hook are the program's, though only the sandbox's are under them. */
    @Test
    void aCopysFramesAreTheProgramsOwn() {
        assertEquals(
                List.of("java.util.concurrent.LinkedBlockingQueue.take", "java.util.concurrent.ThreadPoolExecutor.runWorker"),
                seen(
                        frame("java.base", "java.util.concurrent.locks.LockSupport", "park"),
                        frame(null, "nz.rd.determino.internal.engine.Engine", "park"),
                        frame(null, "nz.rd.determino.internal.sandbox.Rt", "hook"),
                        frame(null, "java.util.concurrent.LinkedBlockingQueue", "take"),
                        frame(null, "java.util.concurrent.ThreadPoolExecutor", "runWorker"),
                        frame(null, "nz.rd.determino.internal.sandbox.Threads", "body")));
    }

    /** The program's own reflective call shows; the sandbox's call of the entry point doesn't. */
    @Test
    void theProgramsOwnReflectiveCallShows() {
        assertEquals(
                List.of(
                        "examples.A.target",
                        "jdk.internal.reflect.DirectMethodHandleAccessor.invoke",
                        "java.lang.reflect.Method.invoke",
                        "examples.A.main"),
                seen(
                        frame("java.base", "java.lang.Thread", "getStackTrace"),
                        frame(null, "nz.rd.determino.internal.sandbox.Rt", "hook"),
                        frame(null, "examples.A", "target"),
                        frame("java.base", "jdk.internal.reflect.DirectMethodHandleAccessor", "invoke"),
                        frame("java.base", "java.lang.reflect.Method", "invoke"),
                        frame(null, "examples.A", "main"),
                        frame("java.base", "jdk.internal.reflect.DirectMethodHandleAccessor", "invoke"),
                        frame("java.base", "java.lang.reflect.Method", "invoke"),
                        frame(null, "nz.rd.determino.internal.sandbox.Nodes", "invokeStatic")));
    }
}
