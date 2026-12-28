package nz.rd.determino.world;

/** Base class of the library's own exceptions. Wrong arguments are an {@link IllegalArgumentException}. */
public abstract class DeterminoException extends RuntimeException {
    private static final long serialVersionUID = 1;

    DeterminoException(String message) {
        super(message);
    }
}
