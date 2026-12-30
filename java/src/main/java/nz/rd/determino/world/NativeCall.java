package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A call of a native method or a C function that a thread is in, carried out by the test ({@link NativeLibrary},
 * {@link EmulatedThread#nativeCall}).
 *
 * <p>What it reads and writes is done by the thread that is in the call. Each {@code read} or {@code write} is one memory access that
 * all threads see at once, whatever its size; other threads may run between two of them. Accesses to native memory are
 * checked as those of Java code are ({@link NativeMemoryException}).
 */
public final class NativeCall {
    private static final Set<String> PRIMITIVE =
            Set.of("boolean[]", "byte[]", "char[]", "short[]", "int[]", "long[]", "float[]", "double[]");

    /** What came of code: a value, or an exception. */
    record Outcome(Object value, JavaException exception) {
        static Outcome of(Supplier<Object> code) {
            try {
                return new Outcome(code.get(), null);
            } catch (JavaException e) {
                return new Outcome(null, e);
            }
        }
    }

    private final EmulatedThread thread;
    private final List<String> words;
    private final EmulatedProcess process;
    private final List<Object> arguments;

    NativeCall(EmulatedThread thread, List<String> words) {
        this.thread = thread;
        this.words = words;
        this.process = thread.process();
        List<Object> all = new ArrayList<>();
        for (int i = 9; i + 1 < words.size(); i += 2) {
            all.add(value(words.get(i), words.get(i + 1)));
        }
        this.arguments = Collections.unmodifiableList(all);
    }

    private Object value(String kind, String text) {
        return kind.equals("bytes") ? text.getBytes(StandardCharsets.ISO_8859_1) : process.value(kind, text);
    }

    private List<String> ask(Object... words) {
        Object[] all = new Object[words.length + 1];
        all[0] = thread.id();
        System.arraycopy(words, 0, all, 1, words.length);
        return thread.world.ask("native", all);
    }

    public EmulatedThread thread() {
        return thread;
    }

    /** Of a C function: the name of its {@link NativeLibrary}. Empty for a native method. */
    public String library() {
        return words.get(1);
    }

    boolean isFunction() {
        return words.get(0).equals("function");
    }

    boolean isLookup() {
        return words.get(0).equals("symbol");
    }

    /** The class of the native method, such as {@code shop.Store}. Empty for a C function. */
    public String className() {
        return words.get(2);
    }

    /** The name of the native method or C function. */
    public String method() {
        return words.get(3);
    }

    /** Such as {@code (JLjava/lang/String;)J}. */
    public String descriptor() {
        return words.get(4);
    }

    /** The object that the native method was called on. Empty for a static method and a C function. */
    public Optional<EmulatedObject> receiver() {
        return Optional.ofNullable((EmulatedObject) process.value("reference", words.get(8)));
    }

    /**
     * The arguments, with the types of {@link EmulatedObject#get}. A C function has a Long for a pointer, and a {@code byte[]} for a
     * struct.
     */
    public List<Object> arguments() {
        return arguments;
    }

    /** An argument that is a whole number or a pointer; 0 for the pointer NULL. The first has the index 0. */
    public long getLong(int argument) {
        Object found = arguments.get(argument);
        return found == null ? 0 : (Long) found;
    }

    /** An argument that is a String, or null. */
    public String getString(int argument) {
        return (String) arguments.get(argument);
    }

    /** An argument that is an object or an array, or null. */
    public EmulatedObject getObject(int argument) {
        return (EmulatedObject) arguments.get(argument);
    }

    /** Reads native memory. */
    public byte[] read(long address, int size) {
        return ask("loads", address, size).get(0).getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Reads the bytes of a C string, up to the zero that ends it. Each byte is a memory access of its own. */
    public byte[] readCString(long address) {
        StringBuilder found = new StringBuilder();
        for (long at = address;; at++) {
            byte b = read(at, 1)[0];
            if (b == 0) {
                return found.toString().getBytes(StandardCharsets.ISO_8859_1);
            }
            found.append((char) (b & 0xff));
        }
    }

    /** Writes to native memory. */
    public void write(long address, byte[] data) {
        ask("stores", address, new String(data, StandardCharsets.ISO_8859_1));
    }

    private long[] array(EmulatedObject array) {
        List<String> found = thread.world.ask("array", process.id, array.address());
        if (found.isEmpty()) {
            throw new IllegalArgumentException("not an array: " + array);
        }
        return found.stream().mapToLong(Long::parseLong).toArray();
    }

    /** The bytes of all elements of an array. */
    public byte[] readArray(EmulatedObject array) {
        return readArray(array, 0, (int) array(array)[2]);
    }

    /** The bytes of {@code count} elements of an array, from element {@code start} on. */
    public byte[] readArray(EmulatedObject array, int start, int count) {
        long[] of = array(array);
        long at = part(of, start, count);
        return count == 0 ? new byte[0] : read(at, (int) (count * of[1]));
    }

    /** Writes bytes into an array of a primitive type, from element {@code start} on. */
    public void writeArray(EmulatedObject array, int start, byte[] data) {
        if (!PRIMITIVE.contains(array.className())) {
            throw new IllegalArgumentException("not an array of a primitive type: " + array);
        }
        long[] of = array(array);
        if (data.length % of[1] != 0) {
            throw new IllegalArgumentException(
                    data.length + " bytes are no whole number of elements of " + of[1] + " bytes");
        }
        long at = part(of, start, (int) (data.length / of[1]));
        if (data.length > 0) {
            write(at, data);
        }
    }

    private static long part(long[] of, int start, int count) {
        if (start < 0 || count < 0 || (long) start + count > of[2]) {
            throw new IllegalArgumentException(
                    "elements " + start + " to " + ((long) start + count) + " of an array of " + of[2]);
        }
        return of[0] + start * of[1];
    }

    /** Allocates a block of native memory, as {@code malloc} does, and returns its address. */
    public long allocate(long size) {
        return Long.parseLong(ask("allocates", size).get(0));
    }

    /** Frees a block of native memory, as {@code free} does. */
    public void free(long address) {
        ask("frees", address);
    }

    /**
     * Sets {@code errno}, for a C function that the program calls with {@code Linker.Option.captureCallState("errno")}. Other
     * programs cannot see it.
     */
    public void setErrno(int errno) {
        ask("errno", errno);
    }

    /**
     * Calls a Java method, {@code Class.method} or, for one of several, {@code Class.method(I)V}, as JNI's functions do. Unless it is
     * static, the first argument is the object. {@code Class.<init>} makes a new object. The class must be loaded already. The
     * thread runs the method from here on. A {@link NativeFunction} returns the {@link JavaCall} to wait for it. If a test does
     * the native call by hand, it runs the world until the run ends with {@link Ended.Reason#NATIVE_CALL}, and then has the result
     * from {@link #result}.
     */
    public JavaCall upcall(String method, Object... arguments) {
        return start(method, 0, arguments);
    }

    /** As {@link #upcall(String, Object...)}, for a pointer to a function that Java gave out ({@code Linker.upcallStub}). */
    public JavaCall upcall(long function, Object... arguments) {
        return start("", function, arguments);
    }

    private JavaCall start(String method, long function, Object[] arguments) {
        List<Object> all = new ArrayList<>(List.of("invoke", method, function));
        for (Object a : arguments) {
            all.addAll(given(a));
        }
        ask(all.toArray());
        return new JavaCall();
    }

    private static List<String> given(Object value) {
        if (value == null) {
            return List.of("reference", "0");
        } else if (value instanceof Boolean) {
            return List.of("truth", value.toString());
        } else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return List.of("whole", value.toString());
        } else if (value instanceof Float || value instanceof Double) {
            double d = ((Number) value).doubleValue();
            return List.of("float", Double.isInfinite(d) ? d > 0 ? "inf" : "-inf" : Double.toString(d));
        } else if (value instanceof String || value instanceof Character) {
            return List.of("text", value.toString());
        } else if (value instanceof byte[] b) {
            return List.of("bytes", new String(b, StandardCharsets.ISO_8859_1));
        } else if (value instanceof EmulatedObject o) {
            return List.of("reference", Long.toString(o.address()));
        }
        throw new IllegalArgumentException("not a value for the program: " + value.getClass().getName());
    }

    /** Whether a call of Java that this native code made is over. {@link #result} has what it returned. */
    public boolean isDone() {
        return !words.get(5).isEmpty();
    }

    /**
     * What the call of Java returned ({@link #upcall}), or null.
     *
     * @throws JavaException if it threw an exception
     */
    public Object result() {
        if (!isDone()) {
            throw new IllegalStateException(this + " has not come back from a call of Java");
        }
        Outcome outcome = outcome();
        if (outcome.exception != null) {
            throw outcome.exception;
        }
        return outcome.value;
    }

    Outcome outcome() {
        Object found = value(words.get(6), words.get(7));
        if (words.get(5).equals("returned")) {
            return new Outcome(found, null);
        }
        EmulatedObject exception = (EmulatedObject) found;
        return new Outcome(null, new JavaException(exception.className(), (String) exception.get("detailMessage"), exception));
    }

    /**
     * The native method returns this value: a number, a Boolean, a Character, a String for a new String, a {@code byte[]} for a new
     * array, an {@link EmulatedObject} that exists already, or null for null or a method that returns nothing. A C function
     * returns a number for a pointer, or null for NULL, and a {@code byte[]} for a struct.
     */
    public void returnValue(Object value) {
        List<Object> all = new ArrayList<>(List.of("returns"));
        all.addAll(given(value));
        ask(all.toArray());
    }

    /** The native method throws a new exception of this class, or the one that a call of Java threw. */
    public void throwException(JavaException exception) {
        if (exception.throwable().isPresent()) {
            ask("rethrows", exception.throwable().get().address());
        } else if (exception.text().isPresent()) {
            ask("throws", exception.className(), exception.text().get());
        } else {
            ask("throws", exception.className());
        }
    }

    String name() {
        return isFunction() ? "C function " + method() : "native method " + className() + "." + method() + descriptor();
    }

    @Override
    public String toString() {
        return name() + " in " + thread;
    }
}
