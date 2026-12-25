package examples.jdk;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;

/** A library that calls the JDK by reflection, as one built for an older Java does. */
public class ReflectingLibrary {
    /** The library, which a scenario may treat as thread-safe: not stepped inside. */
    public static class Library {
        static Object invoked(Class<?> c, String method) throws Exception {
            return c.getMethod(method).invoke(null);
        }

        static Object byHandle(Class<?> c, String method, Class<?> returns) throws Throwable {
            return MethodHandles.lookup()
                    .findStatic(c, method, MethodType.methodType(returns))
                    .invoke();
        }

        static Object put(Object map, Object key) throws Exception {
            Map.class.getMethod("put", Object.class, Object.class).invoke(map, key, "v");
            return map;
        }
    }

    /** A class loader of the library's, whose method the JDK calls. */
    public static class LibraryLoader extends ClassLoader {
        LibraryLoader() {
            super(null);
        }

        @Override
        protected Enumeration<URL> findResources(String name) {
            return Collections.enumeration(List.of());
        }
    }

    public static String all() throws Throwable {
        return Library.invoked(System.class, "nanoTime")
                + " " + Library.byHandle(System.class, "nanoTime", long.class)
                + " " + ((Map<?, ?>) Library.invoked(System.class, "getenv")).size()
                + " " + ((Map<?, ?>) Library.invoked(System.class, "getProperties")).get("user.name")
                + " " + Library.put(new java.util.HashMap<>(), "k")
                + " " + new LibraryLoader().getResources("none").hasMoreElements();
    }
}
