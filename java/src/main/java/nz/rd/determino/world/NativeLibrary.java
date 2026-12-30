package nz.rd.determino.world;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A library of native methods (JNI), C functions ({@code java.lang.foreign}), or both, whose code is functions of the test
 * ({@link AbstractProcess#nativeLibrary}):
 *
 * <pre>{@code
 * jvm.nativeLibrary("store")                                   // for System.loadLibrary("store")
 *         .method("Store.open", call -> call.allocate(call.getLong(0)))
 *         .method("Store.close", call -> { call.free(call.getLong(0)); return null; })
 *         .function("store_size", call -> 8);                  // for a program that calls it with a Linker
 * }</pre>
 *
 * A run calls the function when a thread's turn comes to a native method, and the function does all of the call at once,
 * unless it calls Java ({@link JavaCall}). To let other threads run in the middle of a call, hold the thread at the method and do
 * the call by hand ({@link EmulatedThread#nativeCall}).
 *
 * <p>A copy of the world uses the same functions, so what they should remember belongs in native memory rather than in the
 * test's variables. A world with such a library cannot rewind.
 */
public final class NativeLibrary {
    private final String name;
    private final Map<String, NativeFunction> methods = new HashMap<>();
    private final Map<String, Optional<NativeFunction>> functions = new HashMap<>();

    NativeLibrary(String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    /**
     * Sets the code of a native method, {@code Class.method} with or without the package, or with the descriptor,
     * {@code Class.method(J)V}, for one of several.
     */
    public NativeLibrary method(String method, NativeFunction function) {
        methods.put(method, function);
        return this;
    }

    /**
     * Sets the code of a C function that the program looks up with a {@code SymbolLookup}. The program does not find names that
     * have none.
     */
    public NativeLibrary function(String function, NativeFunction code) {
        functions.put(function, Optional.of(code));
        return this;
    }

    /** The program does not find this C function, also if the C library has it built in. */
    public NativeLibrary withoutFunction(String function) {
        functions.put(function, Optional.empty());
        return this;
    }

    Optional<Boolean> has(NativeCall call) {
        return name.equals(call.library()) ? Optional.ofNullable(functions.get(call.method())).map(Optional::isPresent)
                : Optional.empty();
    }

    Optional<NativeFunction> function(NativeCall call) {
        if (call.isFunction()) {
            return name.equals(call.library()) ? functions.getOrDefault(call.method(), Optional.empty()) : Optional.empty();
        }
        String whole = call.className();
        String simple = whole.substring(whole.lastIndexOf('.') + 1);
        for (String of : List.of(whole, simple, simple.substring(simple.lastIndexOf('$') + 1))) {
            for (String method : List.of(call.method() + call.descriptor(), call.method())) {
                NativeFunction found = methods.get(of + "." + method);
                if (found != null) {
                    return Optional.of(found);
                }
            }
        }
        return Optional.empty();
    }
}
