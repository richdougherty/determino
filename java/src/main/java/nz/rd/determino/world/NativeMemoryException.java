package nz.rd.determino.world;

/**
 * The program used memory outside the heap wrongly: after it was freed or unmapped, beside a block, or, where a test asks for
 * it, before anything was written there; or it freed what is no block. The message says which thread did it and where, and
 * where the block was allocated and freed.
 */
public final class NativeMemoryException extends DeterminoException {
    private static final long serialVersionUID = 1;

    NativeMemoryException(String what) {
        super(what);
    }
}
