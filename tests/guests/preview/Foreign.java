import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.StructLayout;
import java.lang.invoke.MethodHandle;
import static java.lang.foreign.ValueLayout.*;

/** Calls C functions: those of the C library, and those of a library that a script plays. */
public class Foreign {
    static final Linker LINKER = Linker.nativeLinker();
    static final StructLayout POINT = MemoryLayout.structLayout(JAVA_BYTE.withName("kind"), MemoryLayout.paddingLayout(3),
            JAVA_INT.withName("x"), JAVA_LONG.withName("y"));

    static MethodHandle c(String name, FunctionDescriptor d, Linker.Option... options) {
        return LINKER.downcallHandle(LINKER.defaultLookup().find(name).get(), d, options);
    }

    public static void main(String[] args) throws Throwable {
        MethodHandle malloc = c("malloc", FunctionDescriptor.of(ADDRESS, JAVA_LONG));
        MethodHandle free = c("free", FunctionDescriptor.ofVoid(ADDRESS));
        MethodHandle strlen = c("strlen", FunctionDescriptor.of(JAVA_LONG, ADDRESS));
        MethodHandle strcat = c("strcat", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
        MethodHandle strcmp = c("strcmp", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        MethodHandle memcmp = c("memcmp", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG));
        MethodHandle memset = c("memset", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, JAVA_LONG));
        MethodHandle memcpy = c("memcpy", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_LONG));
        MethodHandle realloc = c("realloc", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_LONG));
        MethodHandle calloc = c("calloc", FunctionDescriptor.of(ADDRESS, JAVA_LONG, JAVA_LONG));
        MethodHandle abs = c("abs", FunctionDescriptor.of(JAVA_INT, JAVA_INT));
        MethodHandle toupper = c("toupper", FunctionDescriptor.of(JAVA_INT, JAVA_INT));
        MemorySegment block = ((MemorySegment) malloc.invokeExact(32L)).reinterpret(32);
        MemorySegment same = (MemorySegment) memset.invokeExact(block, 0x141, 31L);
        block.set(JAVA_BYTE, 3, (byte) 0);
        block.set(JAVA_BYTE, 20, (byte) 0);
        System.out.println((long) strlen.invokeExact(block) + " " + (same.address() == block.address()));
        same = (MemorySegment) strcat.invokeExact(block, block.asSlice(16));
        System.out.println((long) strlen.invokeExact(block));
        System.out.println(Integer.signum((int) strcmp.invokeExact(block, block.asSlice(1))) + " "
                + (int) strcmp.invokeExact(block.asSlice(4), block.asSlice(4)) + " "
                + (int) memcmp.invokeExact(block, block.asSlice(16), 4L) + " "
                + Integer.signum((int) memcmp.invokeExact(block, block.asSlice(16), 5L)));
        MemorySegment zeros = ((MemorySegment) calloc.invokeExact(4L, 8L)).reinterpret(32);
        System.out.println(zeros.get(JAVA_LONG, 24) + " " + zeros.get(JAVA_LONG, 0));
        zeros.set(JAVA_LONG, 8, 77);
        zeros = ((MemorySegment) realloc.invokeExact(zeros, 64L)).reinterpret(64);
        zeros.set(JAVA_LONG, 56, 78);
        same = (MemorySegment) memcpy.invokeExact(zeros.asSlice(16), zeros.asSlice(8), 8L);
        System.out.println(zeros.get(JAVA_LONG, 8) + " " + zeros.get(JAVA_LONG, 16) + " " + zeros.get(JAVA_LONG, 56));
        System.out.println((int) abs.invokeExact(-5) + " " + (char) (int) toupper.invokeExact((int) 'q'));
        free.invokeExact(block);
        free.invokeExact(zeros);
        free.invokeExact(MemorySegment.NULL);
        if (args.length > 0) {
            library(args[0]);
        }
        if (args.length > 1) {
            free.invokeExact(block);
        }
    }

    static void library(String name) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup lookup = SymbolLookup.libraryLookup(name, arena);
            System.out.println(lookup.find("absent").isPresent());
            MethodHandle mixes = LINKER.downcallHandle(lookup.find("mixes").get(),
                    FunctionDescriptor.of(JAVA_DOUBLE, JAVA_BYTE, JAVA_CHAR, JAVA_SHORT, JAVA_FLOAT, JAVA_BOOLEAN, ADDRESS));
            MemorySegment text = arena.allocateUtf8String("héllo");
            System.out.println((double) mixes.invokeExact((byte) -2, 'é', (short) -3, 1.5f, true, text));
            MethodHandle moves = LINKER.downcallHandle(lookup.find("moves").get(),
                    FunctionDescriptor.of(POINT, POINT, JAVA_INT));
            MemorySegment point = arena.allocate(POINT);
            point.set(JAVA_BYTE, 0, (byte) 1);
            point.set(JAVA_INT, 4, 2);
            point.set(JAVA_LONG, 8, 3);
            MemorySegment moved = (MemorySegment) moves.invokeExact((java.lang.foreign.SegmentAllocator) arena, point, 10);
            System.out.println(moved.get(JAVA_BYTE, 0) + " " + moved.get(JAVA_INT, 4) + " " + moved.get(JAVA_LONG, 8));
            StructLayout state = Linker.Option.captureStateLayout();
            MethodHandle fails = LINKER.downcallHandle(lookup.find("fails").get(), FunctionDescriptor.of(JAVA_INT),
                    Linker.Option.captureCallState("errno"));
            MemorySegment captured = arena.allocate(state);
            int result = (int) fails.invokeExact(captured);
            System.out.println(result + " " + (int) state.varHandle(MemoryLayout.PathElement.groupElement("errno")).get(captured));
        }
    }
}
