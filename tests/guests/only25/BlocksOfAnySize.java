import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

/** Blocks of C's with no bytes, which are freed like others, and one of more than 32 bits can count. */
public class BlocksOfAnySize {
    static final Linker LINKER = Linker.nativeLinker();

    static MethodHandle of(String name, FunctionDescriptor type) {
        return LINKER.downcallHandle(LINKER.defaultLookup().find(name).get(), type);
    }

    public static void main(String[] args) throws Throwable {
        MethodHandle malloc = of("malloc", FunctionDescriptor.of(ADDRESS, JAVA_LONG));
        MethodHandle calloc = of("calloc", FunctionDescriptor.of(ADDRESS, JAVA_LONG, JAVA_LONG));
        MethodHandle free = of("free", FunctionDescriptor.ofVoid(ADDRESS));
        free.invokeExact((MemorySegment) malloc.invokeExact(0L));
        free.invokeExact((MemorySegment) calloc.invokeExact(0L, 8L));
        System.out.println("freed");
        long size = 5L << 30;
        MemorySegment large = ((MemorySegment) malloc.invokeExact(size)).reinterpret(size);
        large.set(JAVA_BYTE, size - 1, (byte) 7);
        System.out.println(large.get(JAVA_BYTE, size - 1));
        free.invokeExact(large);
        System.out.println("freed");
    }
}
