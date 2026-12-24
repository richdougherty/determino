package examples;

import java.lang.invoke.MethodHandles;
import java.util.Base64;

/**
 * Defines a class from bytes (argument: Base64, a class in this package) and prints what its
 * static {@code String run()} returns, or the method that a second argument names.
 */
public class DefinedClass {
    public static void main(String[] args) throws Exception {
        Class<?> c = MethodHandles.lookup().defineClass(Base64.getDecoder().decode(args[0]));
        System.out.println(c.getMethod(args.length > 1 ? args[1] : "run").invoke(null));
    }
}
