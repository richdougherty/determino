package nz.rd.determino.world;

/** The kernel refused what a {@link PlayedProcess} asked of it. The process goes on. */
public final class KernelException extends RuntimeException {
    private static final long serialVersionUID = 1;

    private final String error;

    KernelException(String error, String call) {
        super(error + " from " + call);
        this.error = error;
    }

    /** The error by the name that POSIX gives it, as {@code ENOENT}. */
    public String error() {
        return error;
    }
}
