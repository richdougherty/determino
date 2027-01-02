import java.io.*;
import java.lang.invoke.*;
import java.lang.reflect.*;
import java.util.concurrent.locks.LockSupport;

/** Details that the class library's own tests look at. */
public class SmallThings {
    static Object held = "a text";

    /** A DEX file with an empty class `sameFieldNames`. */
    static final String DEX =
            "ZGV4CjAzOQD0ZusRuDsuieHTphNbmUc7qx8WvkgSCRuQAgAAcAAAAHhWNBIAAAAAAAAAAPwBAAAIAAAAcAAAAAQAAACQAAAAAQAAAKAAAAABAA"
            + "AArAAAAAIAAAC0AAAAAQAAAMQAAACsAQAA5AAAAAABAAAIAQAACwEAAB8BAAAxAQAANAEAADcBAABMAQAAAQAAAAIAAAADAAAABAAAAAQAAAAD"
            + "AAAAAAAAAAIAAAAFAAAAAQAAAAAAAAACAAAAAAAAAAIAAAABAAAAAQAAAAAAAAAGAAAAAAAAAO0BAAAAAAAAAQABAAEAAAD8AAAABAAAAHAQAA"
            + "AAAA4AAQAOAAY8aW5pdD4AAUkAEkxqYXZhL2xhbmcvT2JqZWN0OwAQTHNhbWVGaWVsZE5hbWVzOwABVgABYQATc2FtZUZpZWxkTmFtZXMuamF2"
            + "YQCeAX5+RDh7ImJhY2tlbmQiOiJkZXgiLCJjb21waWxhdGlvbi1tb2RlIjoiZGVidWciLCJoYXMtY2hlY2tzdW1zIjpmYWxzZSwibWluLWFwaS"
            + "I6MzYsInNoYS0xIjoiNWRkNjAwYzE2MmQ3MjhkZGE0MDJlNDQ2YzI2Y2FmZTFkNDdiN2VjNiIsInZlcnNpb24iOiI4LjEwLjEzLWRldiJ9AAAB"
            + "AQAAAQGBgATkAQAAAAwAAAAAAAAAAQAAAAAAAAABAAAACAAAAHAAAAACAAAABAAAAJAAAAADAAAAAQAAAKAAAAAEAAAAAQAAAKwAAAAFAAAAAg"
            + "AAALQAAAAGAAAAAQAAAMQAAAABIAAAAQAAAOQAAAADIAAAAQAAAPwAAAACIAAACAAAAAABAAAAIAAAAQAAAO0BAAAAEAAAAQAAAPwBAAA=";

    static synchronized void held() {}

    static class Saved implements Serializable {
        public synchronized int first() { return 1; }

        public static synchronized native void second();
    }

    public static void main(String[] args) throws Exception {
        // A file to whose end all is written stands at its end.
        File file = File.createTempFile("end", ".txt");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(new byte[10]);
            System.out.println(out.getChannel().position());
        }
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            System.out.println(out.getChannel().position());
        }
        file.delete();
        // Woken before it starts, a thread doesn't wait.
        Thread t = new Thread(() -> {
            LockSupport.park();
            System.out.println("came through");
        });
        LockSupport.unpark(t);
        t.start();
        t.join();
        Method m = SmallThings.class.getDeclaredMethod("held");
        System.out.println(m + " " + m.getModifiers());
        System.out.println(ObjectStreamClass.lookup(Saved.class).getSerialVersionUID());
        // What isn't a box can't be taken out of one.
        VarHandle handle = MethodHandles.lookup().findStaticVarHandle(SmallThings.class, "held", Object.class);
        try {
            int i = (int) handle.get();
            System.out.println(i);
        } catch (RuntimeException e) {
            System.out.println(e.getClass().getName());
        }
        // No terminal is there whose echo could be turned off.
        Constructor<Console> c = Console.class.getDeclaredConstructor(InputStream.class, OutputStream.class);
        c.setAccessible(true);
        try {
            c.newInstance(new ByteArrayInputStream("secret\n".getBytes()), new ByteArrayOutputStream()).readPassword();
            System.out.println("read");
        } catch (IOError e) {
            System.out.println(e.getMessage());
        }
        // The program's own loader takes a class of a file that isn't on the class path.
        File dex = File.createTempFile("one", ".dex");
        java.nio.file.Files.write(dex.toPath(), java.util.Base64.getDecoder().decode(DEX));
        dex.setReadOnly();
        Class<?> files = Class.forName("dalvik.system.DexFile");
        Object opened = files.getConstructor(File.class).newInstance(dex);
        Method load = files.getMethod("loadClass", String.class, ClassLoader.class);
        for (String name : new String[] {"sameFieldNames", "nothing"}) {
            System.out.println(load.invoke(opened, name, SmallThings.class.getClassLoader()));
        }
        // An octal number ends before the digit that makes it too large.
        System.out.println("?7".matches("\\0777") + " " + " 0".matches("\\0400") + " " + "\377".matches("\\0377"));
    }
}
