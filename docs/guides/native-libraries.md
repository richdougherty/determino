# Script a native library

A program that uses a library with native code runs in a world if the script supplies the native methods (JNI) or [the C functions](#supply-c-functions-for-javalangforeign) (`java.lang.foreign`). Each one is a Python function. It receives the call's arguments, reads and writes native memory and Java arrays, and returns a value or throws a Java exception. The machine code of the real library does not run, so this tests the Java side: when it calls the library, from which threads, and what it does with handles, buffers, and errors.

This class wraps a store of numbers in native memory. One thread reads from the store while another closes it:

```java
public class Store implements AutoCloseable {
    static { System.loadLibrary("store"); }

    private long handle = open(8);

    static native long open(int slots);
    static native void put(long handle, int slot, long value);
    static native long get(long handle, int slot);
    static native byte[] name(long handle);
    static native void close(long handle);

    long get(int slot) {
        if (handle == 0) throw new IllegalStateException("closed");
        return get(handle, slot);
    }

    public void close() {
        long h = handle;
        handle = 0;
        close(h);
    }

    public static void main(String[] args) throws Exception {
        Store store = new Store();
        put(store.handle, 3, 42);
        System.out.println(new String(name(store.handle)));
        try {
            store.get(8);
        } catch (IndexOutOfBoundsException e) {
            System.out.println(e.getMessage());
        }
        Thread reader = new Thread(() -> System.out.println("read " + store.get(3)), "reader");
        reader.start();
        Thread.sleep(100);
        store.close();
        reader.join();
    }
}
```

## Write the native methods

Create a `NativeLibrary` with the name that the program passes to `System.loadLibrary`, and give it a function for each native method:

```python
import determino

def open_store(call, slots):
    handle = call.allocate(8 * slots)
    call.write(handle, bytes(8 * slots))
    return handle

def put(call, handle, slot, value):
    call.write(handle + 8 * slot, value.to_bytes(8, "little", signed=True))

def get(call, handle, slot):
    if slot >= 8:
        raise determino.JavaException("java.lang.IndexOutOfBoundsException", f"slot {slot}")
    return int.from_bytes(call.read(handle + 8 * slot, 8), "little", signed=True)

def load_store(jvm):
    return determino.NativeLibrary(jvm, "store", {
        "Store.open": open_store,
        "Store.put": put,
        "Store.get(JI)J": get,
        "Store.name": lambda call, handle: b"numbers",
        "Store.close": lambda call, handle: call.free(handle),
    })

world = determino.World()
jvm = world.java("classes", "Store")
load_store(jvm)
world.run()
print(jvm.console, end="")
```

```text
numbers
slot 8
read 42
```

The run calls the function when the thread reaches the native method. A method's name can include its descriptor, as `Store.get(JI)J` does here, which tells overloaded methods apart.

| Java type | As an argument | As a result |
|---|---|---|
| `int`, `long`, and the other integer types | `int` | `int` |
| `boolean` | `bool` | `bool` |
| `char` | a `str` of one character | a `str` of one character |
| `float`, `double` | `float` | `float` or `int` |
| `String` | `str` | `str`, which creates a new String |
| `byte[]` | `Array`, for `call.read_array` and `call.write_array` | `bytes`, which creates a new array |
| any other object | `Object` or `Array`, with its fields and elements | an `Object` or `Array` that exists already |
| `null`, or no result | `None` | `None` |

For a direct buffer, `buffer.address` is the address of its first byte: `call.read(buffer.address, 16)`.

## Load the library from a file

Many libraries unpack their native code from a jar to a temporary file and pass its path to `System.load`. Give the file's name, with `*` where it varies: `determino.NativeLibrary(jvm, "*store*.so")`. The file's contents are ignored. If no `NativeLibrary` has that name, the program gets an `UnsatisfiedLinkError`, and `ended.diagnostics` names the file: libraries such as Netty then use their Java code instead.

## Run other threads during a native call

A function performs the whole call at once. To let other threads run in the middle of a call, hold its thread at the method and perform the call by hand through `Thread.native_call`:

```python
world = determino.World()
jvm = world.java("classes", "Store")
load_store(jvm)
reader = jvm.begin("reader").until("Store.get(JI)J")
call = reader.native_call
print(call.method, call.arguments)
world.run(hold=reader)
try:
    call.read(call.arguments[0] + 8 * call.arguments[1], 8)
except determino.NativeMemoryError as e:
    print(str(e).split(" at ")[0])
```

```text
get [451472, 3]
native memory error: use after free: load of 8 bytes
```

The main thread closed the store while the reader was in `get`. On a real JVM, the native code would read freed memory. The checks of [off-heap memory](native-memory.md) apply to scripted native methods as they do to Java code.

`call.return_value(value)` and `call.throw_exception("java.io.IOException", "message")` end a call that is done by hand. A call that the script leaves open is passed to the library's function in the next run.

## Call back into Java

Native code often calls a listener, or creates an object to return. In a function, `yield call.upcall(...)` calls a Java method and waits for its result. This library tells a listener how far a copy has come:

```java
public class Copier {
    static { System.loadLibrary("copier"); }

    interface Progress { boolean copied(int blocks); }

    static native int copy(int blocks, Progress progress);

    public static void main(String[] args) {
        System.out.println(copy(5, n -> {
            System.out.println("copied " + n);
            return n < 3;
        }));
        try {
            copy(5, n -> { throw new IllegalStateException("closed at " + n); });
        } catch (IllegalStateException e) {
            System.out.println(e.getMessage());
        }
    }
}
```

```python
def copy(call, blocks, progress):
    for done in range(1, blocks + 1):
        if not (yield call.upcall("Copier$Progress.copied", progress, done)):
            return done
    return blocks

world = determino.World()
jvm = world.java("classes", "Copier")
determino.NativeLibrary(jvm, "copier", {"Copier.copy": copy})
world.run()
print(jvm.console, end="")
```

```text
copied 1
copied 2
copied 3
3
closed at 1
```

The thread runs the Java method step by step like any other code, so other threads can run in the middle of it.

- The first argument is the object, unless the method is static. The other arguments and the result convert as in the table above.
- A descriptor tells overloaded methods apart: `call.upcall("Store.get(JI)J", handle, 3)`.
- `yield call.upcall("Order.<init>", 7)` creates an object, which the function can return or pass on.
- If the Java method throws, `yield` raises a `JavaException`. Catch it to handle the exception as native code does with `ExceptionClear`. Otherwise the native method throws the same exception object.
- The class must be loaded already.

When you perform a native call by hand, `call.upcall(...)` starts the Java method. The run ends with the reason `native call` when that method is done, and `thread.native_call.result` has its result.

## Supply C functions for java.lang.foreign

A program that calls C through `Linker.nativeLinker()` needs no script for these functions of the C library: `abs`, `calloc`, `free`, `getpagesize`, `getpid`, `labs`, `malloc`, `memcmp`, `memcpy`, `memmove`, `memset`, `posix_madvise`, `realloc`, `strcat`, `strcmp`, `strcpy`, `strlen`, `strncmp`, `tolower`, and `toupper`. The script supplies all others in `functions`:

```java
import java.lang.foreign.*;
import java.lang.invoke.*;
import static java.lang.foreign.ValueLayout.*;

public class Sort {
    static int compare(MemorySegment a, MemorySegment b) {
        return Integer.compare(a.get(JAVA_INT, 0), b.get(JAVA_INT, 0));
    }

    public static void main(String[] args) throws Throwable {
        Linker linker = Linker.nativeLinker();
        AddressLayout pointer = ADDRESS.withTargetLayout(JAVA_INT);
        MethodHandle compare = MethodHandles.lookup().findStatic(Sort.class, "compare",
            MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class));
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup library = SymbolLookup.libraryLookup("libsort.so", arena);
            MethodHandle smaller = linker.downcallHandle(library.find("smaller").get(),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
            MemorySegment stub = linker.upcallStub(compare, FunctionDescriptor.of(JAVA_INT, pointer, pointer), arena);
            MemorySegment a = arena.allocate(4), b = arena.allocate(4);
            a.set(JAVA_INT, 0, 8);
            b.set(JAVA_INT, 0, 5);
            System.out.println((int) smaller.invokeExact(a, b, stub));
        }
    }
}
```

```python
def smaller(call, a, b, compare):
    order = yield call.upcall(compare, a, b)
    return int.from_bytes(call.read(a if order < 0 else b, 4), "little", signed=True)

world = determino.World()
jvm = world.java("classes", "Sort", options=["--enable-preview"])
determino.NativeLibrary(jvm, "libsort.so", functions={"smaller": smaller})
world.run()
print(jvm.console.splitlines()[-1])
```

```text
5
```

- A pointer is an `int`, or `None` for null. A struct passed by value is `bytes`, in both directions.
- `call.upcall(pointer, ...)` calls an upcall stub. A call of a stub whose arena is closed stops the run with an error.
- `call.read_c_string(pointer)` reads a C string. `call.set_errno(11)` sets the value that `Linker.Option.captureCallState("errno")` captures.
- `None` in place of a function means that the library does not have it, so `SymbolLookup.find` returns an empty `Optional`.
- A `NativeLibrary` with the name `c` adds functions to the C library or replaces them.
- The checks of [off-heap memory](native-memory.md) cover memory from C's `malloc` as well.

`java.lang.foreign` is final since JDK 22. JDK 21 has it as a preview, which needs `--enable-preview` as above.

## Write the library in Java

The Java library has the same classes. The functions are lambdas that take the call:

```java
Machine jvm = world.java("classes", "Copier").start();
jvm.nativeLibrary("copier").method("Copier.copy", call -> copy(call, 1));
world.run().go();
```

```java
static Object copy(NativeCall call, int done) {
    if (done > call.getLong(0)) {
        return done - 1;
    }
    return call.upcall("Copier$Progress.copied", call.getObject(1), done)
        .thenApply(goOn -> (Boolean) goOn ? copy(call, done + 1) : done);
}
```

`getLong`, `getString`, and `getObject` return an argument by its index. Where a Python function uses `yield`, a Java function returns the call and says with `thenApply` what happens after it. `exceptionally` handles an exception. `function` adds a C function, and `thread.nativeCall()` performs a call by hand.

## Rules for native methods in Python

- Keep the library's state in native memory rather than in Python variables. A copy of the world has its own memory, but calls the same functions.
- Each `read` or `write` is one memory access that all threads see at once, whatever its size. The thread's earlier stores are in memory before the call begins.
- A native method can return new strings and byte arrays, or objects that exist already.
- A copy of a world cannot continue a function that waits for Java. Copy the world before or after the call.
- A C function cannot call Java by JNI's rules and throw: an exception that leaves an upcall stub ends the JVM, as on a real one.
- A world with a `NativeLibrary` cannot rewind (`undo`, `reverse_continue`). Copy the world and continue from the copy.
- A native method without a function stops the run with `NotModelled`. A library that no `NativeLibrary` names throws `UnsatisfiedLinkError`, as a missing file does.
