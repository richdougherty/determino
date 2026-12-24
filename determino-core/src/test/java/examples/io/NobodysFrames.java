package examples.io;

import java.beans.EventHandler;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.ServiceLoader;
import java.util.stream.Stream;

/** Ways to the host's processes and files on which the stack says little of who asked. */
public final class NobodysFrames {
    private NobodysFrames() {}

    /** All that the thread runs is the JDK's: its proxy for a method handle, and the method. */
    public static String methodHandle() throws Exception {
        MethodHandle all = allProcesses().asType(MethodType.methodType(void.class));
        return ran(MethodHandleProxies.asInterfaceInstance(Runnable.class, all));
    }

    /** The JDK's beans reflect in a class loader of their own. */
    public static String eventHandler() throws Exception {
        return ran(EventHandler.create(Runnable.class, new ProcessBuilder("/none/x"), "start"));
    }

    /** The program's class, which is a proxy by its superclass alone. */
    public static String extendsProxy() throws Exception {
        return ran(new Extends());
    }

    private static final class Extends extends Proxy implements Runnable {
        Extends() {
            super((proxy, method, args) -> null);
        }

        @Override
        public void run() {
            ProcessHandle.allProcesses();
        }
    }

    /** The program's frame is there, below hundreds of the JDK's. */
    public static String farBelow() throws Exception {
        MethodHandle all = allProcesses().asType(MethodType.methodType(void.class));
        Runnable run = MethodHandleProxies.asInterfaceInstance(Runnable.class, all);
        MethodHandle runs = MethodHandles.lookup().findVirtual(Runnable.class, "run", MethodType.methodType(void.class));
        for (int i = 0; i < 300; i++) {
            run = MethodHandleProxies.asInterfaceInstance(Runnable.class, runs.bindTo(run));
        }
        run.run();
        return "done";
    }

    /** A finalizer runs on a thread of the run's, if it has a collector. */
    public static String finalizer() throws Exception {
        make();
        System.gc();
        Thread.sleep(10);
        return "done";
    }

    private static void make() {
        new Finalized();
    }

    private static final class Finalized {
        @Override
        @SuppressWarnings({"removal", "deprecation"})
        protected void finalize() {
            ProcessHandle.allProcesses();
        }
    }

    /** The host's jar {@code jar}, by a class loader of the program's own. */
    public static String serviceOf(String jar) {
        return "" + ServiceLoader.load(Runnable.class, new Names(jar)).findFirst().isPresent();
    }

    public static String bundleOf(String jar) {
        return ResourceBundle.getBundle("bundle", Locale.ROOT, new Names(jar)).getString("k");
    }

    private static final class Names extends ClassLoader {
        private final String jar;

        Names(String jar) {
            super(null);
            this.jar = jar;
        }

        @Override
        protected URL findResource(String name) {
            try {
                return new URL("jar:" + jar + "!/" + name);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        protected Enumeration<URL> findResources(String name) {
            return Collections.enumeration(List.of(findResource(name)));
        }
    }

    private static MethodHandle allProcesses() throws Exception {
        return MethodHandles.lookup()
                .findStatic(ProcessHandle.class, "allProcesses", MethodType.methodType(Stream.class));
    }

    private static String ran(Runnable body) throws Exception {
        Thread t = new Thread(body);
        t.start();
        t.join();
        return "done";
    }
}
