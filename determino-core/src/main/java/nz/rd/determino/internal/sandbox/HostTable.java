package nz.rd.determino.internal.sandbox;

/**
 * A {@code Hashtable} of the run's that stands for the host's {@code Properties} ({@link SeamsRt#toRun}): what a proxy is
 * for an interface.
 */
public interface HostTable {
    /** The host's {@code Properties} it stands for. */
    java.util.Properties determino$host();
}
