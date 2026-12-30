import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import static java.lang.foreign.ValueLayout.*;

/** What JDK 22 and later have more of: a C function that is given the memory of an array. */
public class Foreign25 {
    public static void main(String[] args) throws Throwable {
        Linker linker = Linker.nativeLinker();
        MethodHandle strlen = linker.downcallHandle(linker.defaultLookup().findOrThrow("strlen"),
                FunctionDescriptor.of(JAVA_LONG, ADDRESS), Linker.Option.critical(false));
        System.loadLibrary("sums");
        SymbolLookup lookup = SymbolLookup.loaderLookup();
        MethodHandle sum = linker.downcallHandle(lookup.findOrThrow("sum"),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS), Linker.Option.critical(true));
        MethodHandle fails = linker.downcallHandle(lookup.findOrThrow("fails"), FunctionDescriptor.ofVoid(),
                Linker.Option.captureCallState("errno"));
        System.out.println(linker.canonicalLayouts().get("long").byteSize());
        try (Arena arena = Arena.ofConfined()) {
            System.out.println((long) strlen.invokeExact(arena.allocateFrom("four")));
            int[] numbers = {1, 2, 3, 4};
            int all = (int) sum.invokeExact(MemorySegment.ofArray(numbers).asSlice(4), 3, arena.allocateFrom(JAVA_INT, 100));
            System.out.println(all + " " + numbers[1]);
            StructLayout state = Linker.Option.captureStateLayout();
            MemorySegment captured = arena.allocate(state);
            fails.invokeExact(captured);
            System.out.println(captured.get(JAVA_INT, state.byteOffset(MemoryLayout.PathElement.groupElement("errno"))));
        }
    }
}
