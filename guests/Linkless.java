import java.lang.reflect.InvocationTargetException;

/** What a JVM says that has no linker for native code. By reflection, as it is a preview in 21. */
public class Linkless {
    public static void main(String[] args) throws Exception {
        try {
            Class.forName("java.lang.foreign.Linker").getMethod("nativeLinker").invoke(null);
            System.out.println("it has one");
        } catch (InvocationTargetException e) {
            System.out.println(e.getCause());
        }
    }
}
