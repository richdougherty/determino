package nz.rd.determino.world;

import java.util.Optional;

/**
 * A Java exception in native code. A function of a {@link NativeLibrary} throws it, and the native method throws a new exception
 * of this class. The class is found as the class with the native method finds it, and needs a constructor with one String, or,
 * without a message, one without arguments.
 */
public final class JavaException extends DeterminoException {
    private static final long serialVersionUID = 1;

    private final String className;
    private final String text;
    private final transient EmulatedObject throwable;

    public JavaException(String className) {
        this(className, null, null);
    }

    public JavaException(String className, String message) {
        this(className, message, null);
    }

    JavaException(String className, String message, EmulatedObject throwable) {
        super(message == null ? className : className + ": " + message);
        this.className = className;
        this.text = message;
        this.throwable = throwable;
    }

    public String className() {
        return className;
    }

    /** The message that the exception has in the program. */
    public Optional<String> text() {
        return Optional.ofNullable(text);
    }

    /** The exception itself, of one that a call of Java threw ({@link NativeCall#upcall}). */
    public Optional<EmulatedObject> throwable() {
        return Optional.ofNullable(throwable);
    }
}
