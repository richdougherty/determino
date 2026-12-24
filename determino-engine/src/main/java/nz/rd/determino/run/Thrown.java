package nz.rd.determino.run;

/**
 * What a thread of a run threw, as a copy made outside the sandbox: the class name, message, stack, causes and
 * suppressed exceptions of the original, and nothing of its class. The original may be of a class the run loaded
 * (rewritten for the run, and holding its class loader and everything that loaded), and its methods may be the
 * program's own, which can't be called once the run is over; this copy can be kept, printed and thrown anywhere.
 *
 * <p>Its {@link #toString()} is the original's form, {@code class: message}, so {@link #printStackTrace()} reads as
 * the original's would. The stack shows the program's frames: those of the engine and of the sandbox are taken out,
 * and classes are shown by the names the program knows them by.
 */
public final class Thrown extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String className;
    private final String thread;

    Thrown(String className, String message, String thread) {
        super(message); // Not with a null cause: that would be a cause, and initCause refuses to set another.
        this.className = className;
        this.thread = thread;
    }

    /** The name of the original's class, as the program knows it. */
    public String className() {
        return className;
    }

    /** The name of the thread of the run that threw it (for a cause or a suppressed exception, the same as its outer one's). */
    public String thread() {
        return thread;
    }

    @Override
    public String toString() {
        String message = getLocalizedMessage();
        return message == null ? className : className + ": " + message;
    }
}
