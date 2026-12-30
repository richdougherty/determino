# Script a native library

A program that uses a library with native code (JNI) runs in a world if the script supplies the native methods. Each one is a Python function. It receives the call's arguments, reads and writes native memory and Java arrays, and returns a value or throws a Java exception. The machine code of the real library does not run, so this tests the Java side: when it calls the library, from which threads, and what it does with handles, buffers, and errors.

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

Many libraries unpack their native code from a jar to a temporary file and pass its path to `System.load`. Give the file's name, with `*` where it varies: `determino.NativeLibrary(jvm, "*store*.so")`. The file's contents are ignored.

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

## What to keep in mind

- Keep the library's state in native memory rather than in Python variables. A copy of the world has its own memory, but calls the same functions.
- Each `read` or `write` is one memory access that all threads see at once, whatever its size. The thread's earlier stores are in memory before the call begins.
- A native method cannot call back into Java, and can return only new strings and byte arrays, or objects that exist already.
- A world with a `NativeLibrary` cannot rewind (`undo`, `reverse_continue`). Copy the world and continue from the copy.
- A native method without a function stops the run with `NotModelled`. A library that no `NativeLibrary` names throws `UnsatisfiedLinkError`, as a missing file does.
