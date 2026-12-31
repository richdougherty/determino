import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import static java.lang.foreign.ValueLayout.*;

/** Tells the system how it will use memory, as Lucene does for its mapped files. */
public class Advises {
    public static void main(String[] args) throws Throwable {
        Linker linker = Linker.nativeLinker();
        var advises = linker.defaultLookup().find("posix_madvise");
        var pages = linker.defaultLookup().find("getpagesize");
        System.out.println(advises.isPresent() + " " + pages.isPresent());
        if (advises.isEmpty()) {
            return;
        }
        int page = (int) linker.downcallHandle(pages.get(), FunctionDescriptor.of(JAVA_INT)).invokeExact();
        MethodHandle advise = linker.downcallHandle(advises.get(), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT));
        System.out.println(page);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment at = arena.allocate(2L * page, page);
            for (int advice = -1; advice <= 5; advice++) {
                int whole = (int) advise.invokeExact(at, (long) page, advice);
                int within = (int) advise.invokeExact(at.asSlice(8), 8L, advice);
                System.out.println(advice + ": " + whole + " " + within);
            }
        }
    }
}
