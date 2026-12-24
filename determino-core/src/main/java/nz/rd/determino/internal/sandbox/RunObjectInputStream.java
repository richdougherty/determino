package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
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
                return Class.forName(m.program.loadNameIn(desc.getName()), false, m.world.nodes.node(c).loader);
            } catch (ClassNotFoundException e) {
                // A primitive type's name: the JDK's own.
            }
        }
        return super.resolveClass(desc);
    }
}
