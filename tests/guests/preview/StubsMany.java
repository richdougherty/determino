import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashSet;
import java.util.Set;
import static java.lang.foreign.ValueLayout.*;

/** Makes so many upcall stubs, each in an arena that is closed before the next, and says how many addresses they had. */
public class StubsMany {
    static int compare(MemorySegment a, MemorySegment b) {
        return 0;
    }

    public static void main(String[] args) throws Throwable {
        Linker linker = Linker.nativeLinker();
        MethodHandle compare = MethodHandles.lookup().findStatic(StubsMany.class, "compare",
                MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class));
        FunctionDescriptor type = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS);
        Set<Long> addresses = new HashSet<>();
        int count = Integer.parseInt(args[0]);
        for (int i = 0; i < count; i++) {
            try (Arena arena = Arena.ofConfined()) {
                addresses.add(linker.upcallStub(compare, type, arena).address());
            }
        }
        System.out.println(count + " stubs at " + addresses.size() + " addresses");
    }
}
