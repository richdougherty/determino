package examples.reuse;

import java.io.InputStream;
import java.lang.invoke.MethodHandles;

/** Defines a class in its own loader, from bytes, as a library that generates classes does, and doesn't initialise it. */
public class DefinesInItsLoader {
    static class Generated {}

    public static void main(String[] args) throws Exception {
        try (InputStream in = DefinesInItsLoader.class.getResourceAsStream("DefinesInItsLoader$Generated.class")) {
            System.out.println(
                    MethodHandles.lookup().defineClass(in.readAllBytes()).getName());
        }
    }
}
