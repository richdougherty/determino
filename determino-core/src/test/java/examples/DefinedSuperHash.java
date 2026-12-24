package examples;

import java.lang.invoke.MethodHandles;
import java.util.Base64;

/**
 * A class defined from bytes (argument: Base64) whose {@code hashCode()} is {@code super.hashCode()} named on its JDK
 * superclass, as bytecode other than javac's names it: the identity hash, as {@code System.identityHashCode} gives.
 */
public class DefinedSuperHash {
    public static void main(String[] args) throws Exception {
        Class<?> c = MethodHandles.lookup().defineClass(Base64.getDecoder().decode(args[0]));
        Object o = c.getConstructor().newInstance();
        System.out.println(o.hashCode() == System.identityHashCode(o));
    }
}
