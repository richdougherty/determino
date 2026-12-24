package examples.generated;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Proxy;
import java.util.function.IntSupplier;

/**
 * Racy increments whose code is made at run time, each run by two threads: a lambda, a method reference, a
 * {@link Proxy}'s handler, and classes defined from bytes ({@code Lookup.defineHiddenClass}, {@code Lookup.defineClass},
 * a class loader's {@code defineClass}, by hand and through ByteBuddy, and Mockito's mocks). A lost update ("1") is a
 * race the sandbox saw.
 */
public class Generated {

    private static String twice(Runnable r, IntSupplier result) throws InterruptedException {
        Thread a = new Thread(r);
        Thread b = new Thread(r);
        a.start();
        b.start();
        a.join();
        b.join();
        return String.valueOf(result.getAsInt());
    }

    public static String lambda() throws InterruptedException {
        Box box = new Box();
        return twice(() -> box.n++, box::get);
    }

    public static String methodReference() throws InterruptedException {
        Box box = new Box();
        return twice(box::bump, box::get);
    }

    public static String proxy() throws InterruptedException {
        Box box = new Box();
        Runnable r = (Runnable) Proxy.newProxyInstance(Generated.class.getClassLoader(), new Class<?>[] {Runnable.class}, (p, m, args) -> {
            box.n++;
            return null;
        });
        return twice(r, box::get);
    }

    static byte[] bytesOf(String simpleName) throws IOException {
        // The class file, read as a resource: the class itself is never loaded by these runs.
        try (InputStream in = Generated.class.getResourceAsStream(simpleName + ".class")) {
            return in.readAllBytes();
        }
    }

    private static String run(Class<?> defined) throws Exception {
        Object o = defined.getDeclaredConstructor().newInstance();
        return twice((Runnable) o, (IntSupplier) o);
    }

    public static String hidden() throws Exception {
        return run(MethodHandles.lookup().defineHiddenClass(bytesOf("Racer"), true).lookupClass());
    }

    public static String hiddenSync() throws Exception {
        return run(MethodHandles.lookup().defineHiddenClass(bytesOf("SyncRacer"), true).lookupClass());
    }

    public static String lookupDefine() throws Exception {
        return run(MethodHandles.lookup().defineClass(bytesOf("Racer")));
    }

    /** {@code Lookup.defineClass} called by reflection, as libraries that also run on Java 8 call it. */
    public static String reflectiveLookupDefine() throws Exception {
        java.lang.reflect.Method define = MethodHandles.Lookup.class.getMethod("defineClass", byte[].class);
        return run((Class<?>) define.invoke(MethodHandles.lookup(), (Object) bytesOf("Racer")));
    }

    /** The same through a method handle. */
    public static String methodHandleLookupDefine() throws Throwable {
        java.lang.invoke.MethodHandle define = MethodHandles.publicLookup().findVirtual(MethodHandles.Lookup.class, "defineClass",
                java.lang.invoke.MethodType.methodType(Class.class, byte[].class));
        return run((Class<?>) define.invoke(MethodHandles.lookup(), bytesOf("Racer")));
    }

    /** A class loader of the program's own that defines classes from bytes. */
    static final class BytesLoader extends ClassLoader {
        BytesLoader() {
            super(Generated.class.getClassLoader());
        }

        Class<?> define(byte[] bytes) {
            return defineClass(null, bytes, 0, bytes.length);
        }

        Class<?> defineSlice(byte[] bytes) {
            byte[] padded = new byte[bytes.length + 7];
            System.arraycopy(bytes, 0, padded, 3, bytes.length);
            return defineClass("examples.generated.Racer", padded, 3, bytes.length, null);
        }

        Class<?> defineBuffer(byte[] bytes) {
            return defineClass("examples.generated.Racer", java.nio.ByteBuffer.wrap(bytes), null);
        }
    }

    public static String loaderDefine() throws Exception {
        return run(new BytesLoader().define(bytesOf("Racer")));
    }

    public static String loaderDefineSlice() throws Exception {
        return run(new BytesLoader().defineSlice(bytesOf("Racer")));
    }

    public static String loaderDefineBuffer() throws Exception {
        return run(new BytesLoader().defineBuffer(bytesOf("Racer")));
    }

    public static String loaderDefineSync() throws Exception {
        return run(new BytesLoader().define(bytesOf("SyncRacer")));
    }
}
