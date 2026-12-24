package examples.names;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Prints the names of JDK classes the sandbox may have copied, each way a program can ask for one. */
public class NamesItsClasses {
    public static void main(String[] args) throws Exception {
        Object map = new ConcurrentHashMap<String, String>();
        Class<?> c = map.getClass();
        System.out.println(c.getName());
        System.out.println(c.getSimpleName() + " " + c.getTypeName() + " " + c.getCanonicalName());
        System.out.println(c.getPackageName() + " " + c);
        System.out.println(AtomicInteger.class.getName());
        System.out.println(Class.forName("java.util.concurrent.ConcurrentHashMap") == c);
        System.out.println(new Throwable().getStackTrace()[0].getClassName());
        try {
            ((ConcurrentHashMap<String, String>) map).put(null, "");
        } catch (NullPointerException e) {
            System.out.println(e.getStackTrace()[0].getClassName());
        }
    }
}
