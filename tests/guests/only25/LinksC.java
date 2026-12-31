import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.List;
import static java.lang.foreign.ValueLayout.*;

/// C's types as the linker has them, and a function of C's library.
public class LinksC {
    public static void main(String[] args) throws Throwable {
        Linker linker = Linker.nativeLinker();
        for (String name : List.of("char", "short", "int", "long", "long long", "wchar_t", "size_t", "void*")) {
            var layout = linker.canonicalLayouts().get(name);
            System.out.println(name + ": " + layout.byteSize() + " " + layout.byteAlignment());
        }
        MethodHandle strlen = linker.downcallHandle(linker.defaultLookup().findOrThrow("strlen"),
                FunctionDescriptor.of(JAVA_LONG, ADDRESS));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment text = arena.allocateFrom("four");
            System.out.println((long) strlen.invokeExact(text));
        }
    }
}
