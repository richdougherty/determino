package nz.rd.determino.guest;

/**
 * The JDK's modules, set up when something first asks for one. A JVM does it as it starts (System.initPhase2), some
 * two million instructions of the JDK's own; few programs ask, so the machine leaves it until then. It is a class
 * initializer's work because the first thread to ask then does it, once, and any other waits.
 */
final class Modules {
    static {
        ready(boot());
    }

    private Modules() {}

    /** The JDK's own code: jdk.internal.module.ModuleBootstrap.boot(). */
    private static native ModuleLayer boot();

    /** Puts the layer where the JDK has it. */
    private static native void ready(ModuleLayer layer);
}
