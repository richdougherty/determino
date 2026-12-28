package nz.rd.determino.world;

/** The kernel refused what a {@link ScriptedProcess} asked of it. The process goes on. */
public final class KernelException extends DeterminoException {
    private static final long serialVersionUID = 1;

    private final String error;

    KernelException(String error, String call) {
        super(error + " from " + call);
        this.error = error;
    }

    /** The POSIX name of the error, such as {@code ENOENT}. */
    public String error() {
        return error;
    }
}
