package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * The program's {@code ObjectInputStream}s ({@link SiteRewriter#objectInputStreams}): a class a stream names by a JDK
 * class's name that the run copies is the run's copy. A copy shows the JDK's name ({@link Program#isCopy}), so that is
 * the name a stream holds for it; the JDK's own {@code resolveClass} would find the host's class. (The constructor
 * the JDK makes to read a copy's objects into names it the same way: {@link Program#OTHERS_CLASSES} renames it.)
 */
public class RunObjectInputStream extends ObjectInputStream {
    public RunObjectInputStream(InputStream in) throws IOException {
        super(in);
    }

    protected RunObjectInputStream() throws IOException {
        super();
    }

    @Override
    protected Class<?> resolveClass(ObjectStreamClass desc) throws IOException, ClassNotFoundException {
        Ctx c = Engine.current();
        if (c != null) {
            Machine m = Machine.of(c);
            try {
                // By the run's loader: the program's class, or the run's copy; the JDK's own resolveClass would ask
                // the latest loader on the stack, this class's, and find the host's.
                Class<?> k = Class.forName(m.program.loadNameIn(desc.getName()), false, m.world.nodes.node(c).loader);
                return Program.isCopy(k) && readsIntoTheJdks() ? SeamsRt.host(k) : k;
            } catch (ClassNotFoundException e) {
                // A primitive type's name: the JDK's own.
            }
        }
        return super.resolveClass(desc);
    }

    /**
     * Whether what is read now goes into an object of a JDK class outside, read by that class's own {@code readObject}:
     * its fields hold the JDK's classes and not the run's copies ({@code Throwable}'s list of suppressed exceptions).
     */
    private boolean readsIntoTheJdks() {
        try {
            Object context = CONTEXT.invoke((ObjectInputStream) this);
            Class<?> reads = context == null ? null : ((ObjectStreamClass) DESC.invoke(context)).forClass();
            return reads != null
                    && !Program.isCopy(reads)
                    && (reads.getClassLoader() == null
                            || reads.getClassLoader() == ClassLoader.getPlatformClassLoader());
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code ObjectInputStream.curContext}, whose {@code readObject} is running, and the class that is of. */
    private static final MethodHandle CONTEXT, DESC;

    static {
        try {
            Class<?> context = Class.forName("java.io.SerialCallbackContext");
            CONTEXT = Rt.TRUSTED.findGetter(ObjectInputStream.class, "curContext", context);
            DESC = Rt.TRUSTED.findVirtual(context, "getDesc", MethodType.methodType(ObjectStreamClass.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}
