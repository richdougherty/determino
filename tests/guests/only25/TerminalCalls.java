import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.util.Arrays;

import static java.lang.foreign.ValueLayout.*;

/** What the C library says of a terminal and does with one, as JLine asks it. tests/guests/terminals.py runs it at a real one. */
public class TerminalCalls {
    static final Linker LINKER = Linker.nativeLinker();
    static final MethodHandle isatty = of("isatty", JAVA_INT), name = of("ttyname_r", JAVA_INT, ADDRESS, JAVA_LONG);
    static final MethodHandle get = of("tcgetattr", JAVA_INT, ADDRESS), set = of("tcsetattr", JAVA_INT, JAVA_INT, ADDRESS);
    static final MethodHandle ioctl = of("ioctl", JAVA_INT, JAVA_LONG, ADDRESS);
    static final long SIZE = 0x5413, NEW_SIZE = 0x5414;

    static MethodHandle of(String name, MemoryLayout... arguments) {
        var more = name.equals("ioctl") ? new Linker.Option[] {Linker.Option.firstVariadicArg(2)} : new Linker.Option[0];
        return LINKER.downcallHandle(LINKER.defaultLookup().find(name).get(), FunctionDescriptor.of(JAVA_INT, arguments), more);
    }

    static byte[] modes(Arena arena) throws Throwable {
        MemorySegment to = arena.allocate(60);
        System.out.println("tcgetattr " + (int) get.invokeExact(0, to));
        return to.toArray(JAVA_BYTE);
    }

    public static void main(String[] args) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            System.out.println("a terminal: " + (int) isatty.invokeExact(0) + " " + (int) isatty.invokeExact(77));
            MemorySegment name = arena.allocate(64);
            System.out.println("name: " + (int) TerminalCalls.name.invokeExact(0, name, 64L) + " " + name.getString(0).startsWith("/dev/pts/"));
            System.out.println("too short: " + (int) TerminalCalls.name.invokeExact(0, name, 5L));
            System.out.println("none: " + (int) get.invokeExact(77, name));

            byte[] before = modes(arena);
            System.out.println(Arrays.toString(before));
            MemorySegment to = arena.allocate(60);
            to.copyFrom(MemorySegment.ofArray(before));
            to.set(JAVA_INT, 12, to.get(JAVA_INT, 12) & ~(2 | 8));
            to.set(JAVA_BYTE, 17 + 6, (byte) 3);
            System.out.println("tcsetattr " + (int) set.invokeExact(0, 2, to));
            System.out.println(Arrays.toString(modes(arena)));
            System.out.print("keys? ");
            byte[] keys = new byte[10];
            int n = System.in.read(keys);
            System.out.println(n + " " + new String(keys, 0, n));
            to.copyFrom(MemorySegment.ofArray(before));
            System.out.println("tcsetattr " + (int) set.invokeExact(0, 0, to) + " " + Arrays.equals(before, modes(arena)));

            MemorySegment size = arena.allocate(8);
            System.out.println("size " + (int) ioctl.invokeExact(0, SIZE, size) + " " + Arrays.toString(size.toArray(JAVA_SHORT)));
            size.set(JAVA_SHORT, 2, (short) 132);
            System.out.println("new size " + (int) ioctl.invokeExact(0, NEW_SIZE, size));
            System.out.println("size " + (int) ioctl.invokeExact(0, SIZE, size) + " " + Arrays.toString(size.toArray(JAVA_SHORT)));
            System.out.println("size of none " + (int) ioctl.invokeExact(77, SIZE, size));
        }
    }
}
