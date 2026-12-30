package nz.rd.determino.world;

/** The code of a native method or C function in a {@link NativeLibrary}. */
@FunctionalInterface
public interface NativeFunction {
    /**
     * Does the call and returns its result ({@link NativeCall#returnValue} says of which type), or null if it has none. To
     * wait for Java first, returns what {@link NativeCall#upcall} returns.
     *
     * @throws JavaException to throw a Java exception in the program
     */
    Object call(NativeCall call);
}
