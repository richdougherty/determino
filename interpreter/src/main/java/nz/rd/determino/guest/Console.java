package nz.rd.determino.guest;

import java.io.OutputStream;
import java.io.PrintStream;

/**
 * The program's standard output and error: the streams under System.out and System.err. The JDK's own start-up
 * (System.initPhase1) isn't run, so the machine runs {@link #open} in its place; PrintStream and its encoders are the
 * JDK's own code, stepped, down to {@link #write0}, which the machine keeps as the run's output.
 */
public final class Console extends OutputStream {
    private final int descriptor;

    private Console(int descriptor) {
        this.descriptor = descriptor;
    }

    @Override
    public void write(int b) {
        write0(descriptor, new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) {
        java.util.Objects.checkFromIndexSize(off, len, b.length);
        write0(descriptor, b, off, len);
    }

    static void open() {
        in0(new Input());
        set0(new PrintStream(new Console(1), true), new PrintStream(new Console(2), true));
        // System.getProperties(): the JDK's own code asks it for more than single properties (TimeZone's default).
        java.util.Properties all = new java.util.Properties();
        for (int i = 0; property0(i) != null; i++) {
            all.setProperty(property0(i), System.getProperty(property0(i)));
        }
        properties0(all);
    }

    /** The name of the system's i-th property, or null past the last. */
    private static native String property0(int i);

    private static native void properties0(java.util.Properties all);

    private static native void write0(int descriptor, byte[] b, int off, int len);

    private static native void in0(java.io.InputStream in);

    /** System.in: there, but a run has no input, so a program that asks it for some comes to a native without a model. */
    private static final class Input extends java.io.InputStream {
        @Override
        public int read() {
            return input0();
        }

        @Override
        public int read(byte[] b, int off, int len) {
            return input0();
        }

        @Override
        public int available() {
            return input0();
        }

        @Override
        public void close() {
        }
    }

    private static native int input0();

    private static native void set0(PrintStream out, PrintStream err);
}
