package nz.rd.determino.internal.jdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

/**
 * {@link Bridges}' links of {@code jdk.internal.util.Preconditions.checkIndex}: a copy's call of it (the copy of
 * {@code java.util.Objects.checkIndex}, not stepped inside) throws the JDK's exception when the index is out of bounds, also once C1 has
 * compiled the call. Through a method handle to the JDK's intrinsic, C1's code deoptimized to a stack one argument short:
 * the JSR-166 TCK's {@code Collection8Test} crashed the JVM (SIGSEGV), and {@link #main} threw a
 * {@code NullPointerException} instead of the {@code IndexOutOfBoundsException}.
 */
class BridgesTest {
    private static final String PRECONDITIONS = "jdk/internal/util/Preconditions";

    private static MethodHandle checkIndex(Class<?> index) throws ReflectiveOperationException {
        MethodType type = MethodType.methodType(index, index, index, BiFunction.class);
        return Bridges.link(MethodHandles.lookup(), "checkIndex", type, "static", PRECONDITIONS)
                .dynamicInvoker();
    }

    private static final MethodHandle INT;
    private static final MethodHandle LONG;

    static {
        try {
            INT = checkIndex(int.class);
            LONG = checkIndex(long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Test
    void aBridgedCheckIndexChecksAsTheJdksDoes() throws Throwable {
        assertEquals(3, (int) INT.invokeExact(3, 4, (BiFunction<?, ?, ?>) null));
        assertEquals(3L, (long) LONG.invokeExact(3L, 4L, (BiFunction<?, ?, ?>) null));
        IndexOutOfBoundsException e = assertThrows(
                IndexOutOfBoundsException.class, () -> {
                    int unused = (int) INT.invokeExact(4, 4, (BiFunction<?, ?, ?>) null);
                });
        assertEquals(message(() -> java.util.Objects.checkIndex(4, 4)), e.getMessage());
        e = assertThrows(IndexOutOfBoundsException.class, () -> {
            long unused = (long) LONG.invokeExact(-1L, 4L, (BiFunction<?, ?, ?>) null);
        });
        assertEquals(message(() -> java.util.Objects.checkIndex(-1L, 4L)), e.getMessage());
        // A formatter's exception, as the JDK's callers give one (Preconditions.AIOOBE_FORMATTER).
        Object aioobe = Bridges.link(
                        MethodHandles.lookup(),
                        "AIOOBE_FORMATTER",
                        MethodType.methodType(BiFunction.class),
                        "getstatic",
                        PRECONDITIONS)
                .dynamicInvoker()
                .invoke();
        BiFunction<?, ?, ?> formatter = (BiFunction<?, ?, ?>) aioobe;
        ArrayIndexOutOfBoundsException a = assertThrows(ArrayIndexOutOfBoundsException.class, () -> {
            int unused = (int) INT.invokeExact(7, 2, formatter);
        });
        assertEquals("Index 7 out of bounds for length 2", a.getMessage());
    }

    @Test
    void aBridgedCheckIndexOutOfBoundsThrowsOnceC1HasCompiledIt() throws Exception {
        // C1 only, compiling in the foreground: the call is C1's when the index is first out of bounds.
        List<String> command = new ArrayList<>(List.of(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:TieredStopAtLevel=1",
                "-Xbatch",
                "-cp",
                System.getProperty("java.class.path"),
                BridgesTest.class.getName()));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out;
        try {
            out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
            }
        }
        assertTrue(
                out.contains("int: Index 0 out of bounds for length 0")
                        && out.contains("long: Index 0 out of bounds for length 0"),
                out);
        assertEquals(0, p.exitValue(), out);
    }

    /** Calls the bridged checkIndex hot, then out of bounds, and prints what it threw (in a C1-only JVM). */
    public static void main(String[] args) throws Throwable {
        long sum = 0;
        for (int i = 0; i < 50_000; i++) {
            sum += hotInt(i & 7, 8) + hotLong(i & 7, 8);
        }
        System.out.println("warm " + sum);
        try {
            hotInt(0, 0);
            System.out.println("int: no exception");
        } catch (IndexOutOfBoundsException e) {
            System.out.println("int: " + e.getMessage());
        }
        try {
            hotLong(0, 0);
            System.out.println("long: no exception");
        } catch (IndexOutOfBoundsException e) {
            System.out.println("long: " + e.getMessage());
        }
    }

    private static int hotInt(int index, int length) throws Throwable {
        return (int) INT.invokeExact(index, length, (BiFunction<?, ?, ?>) null);
    }

    private static long hotLong(long index, long length) throws Throwable {
        return (long) LONG.invokeExact(index, length, (BiFunction<?, ?, ?>) null);
    }

    private static String message(Runnable r) {
        try {
            r.run();
        } catch (IndexOutOfBoundsException e) {
            return e.getMessage();
        }
        throw new AssertionError("no exception");
    }
}
