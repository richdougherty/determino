package nz.rd.determino.internal.sandbox;

import java.lang.management.PlatformManagedObject;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadMXBean;
import java.util.List;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * {@code ManagementFactory}'s platform beans for the program: the run's ({@link ManagementBeans}) on a thread of the
 * run, the JDK's own anywhere else. The rewriter sends the program's calls here.
 */
public final class BeansRt {
    private BeansRt() {}

    private static Machine machine() {
        Ctx c = Engine.current();
        return c == null ? null : Machine.of(c);
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getRuntimeMXBean", in = InsteadOf.Code.ALL)
    public static RuntimeMXBean getRuntimeMXBean() {
        Machine m = machine();
        return m == null
                ? java.lang.management.ManagementFactory.getRuntimeMXBean()
                : m.beans.runtime(Engine.current());
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getThreadMXBean", in = InsteadOf.Code.ALL)
    public static ThreadMXBean getThreadMXBean() {
        Machine m = machine();
        return m == null ? java.lang.management.ManagementFactory.getThreadMXBean() : m.beans.threads(Engine.current());
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getMemoryMXBean", in = InsteadOf.Code.ALL)
    public static java.lang.management.MemoryMXBean getMemoryMXBean() {
        Machine m = machine();
        return m == null ? java.lang.management.ManagementFactory.getMemoryMXBean() : m.beans.memory(Engine.current());
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getOperatingSystemMXBean", in = InsteadOf.Code.ALL)
    public static java.lang.management.OperatingSystemMXBean getOperatingSystemMXBean() {
        Machine m = machine();
        return m == null
                ? java.lang.management.ManagementFactory.getOperatingSystemMXBean()
                : m.beans.operatingSystem(Engine.current());
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getClassLoadingMXBean", in = InsteadOf.Code.ALL)
    public static java.lang.management.ClassLoadingMXBean getClassLoadingMXBean() {
        Machine m = machine();
        return m == null
                ? java.lang.management.ManagementFactory.getClassLoadingMXBean()
                : m.beans.classLoading(Engine.current());
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getCompilationMXBean", in = InsteadOf.Code.ALL)
    public static java.lang.management.CompilationMXBean getCompilationMXBean() {
        Machine m = machine();
        return m == null
                ? java.lang.management.ManagementFactory.getCompilationMXBean()
                : m.beans.compilation(Engine.current());
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getGarbageCollectorMXBeans", in = InsteadOf.Code.ALL)
    public static List<java.lang.management.GarbageCollectorMXBean> getGarbageCollectorMXBeans() {
        Machine m = machine();
        return m == null
                ? java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()
                : m.beans.collectors(Engine.current());
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getMemoryPoolMXBeans", in = InsteadOf.Code.ALL)
    public static List<java.lang.management.MemoryPoolMXBean> getMemoryPoolMXBeans() {
        Machine m = machine();
        return m == null
                ? java.lang.management.ManagementFactory.getMemoryPoolMXBeans()
                : m.beans.pools(Engine.current());
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getMemoryManagerMXBeans", in = InsteadOf.Code.ALL)
    public static List<java.lang.management.MemoryManagerMXBean> getMemoryManagerMXBeans() {
        return machine() == null
                ? java.lang.management.ManagementFactory.getMemoryManagerMXBeans()
                : List.copyOf(getGarbageCollectorMXBeans());
    }

    /**
     * The bean of the JVM's own AOT cache: a run's JVM has none, as a JDK without it. The host's would tell of the host JVM's
     * recording, and could end it.
     */
    private static boolean notInARun(Class<?> type) {
        return type != null && machine() != null && type.getName().equals("jdk.management.HotSpotAOTCacheMXBean");
    }

    /** The run's bean of a {@code type} that it has one of; any other type's is the JDK's. */
    @InsteadOf(value = "java.lang.management.ManagementFactory.getPlatformMXBean", in = InsteadOf.Code.ALL)
    public static <T extends PlatformManagedObject> T getPlatformMXBean(Class<T> type) {
        if (notInARun(type)) {
            return null;
        }
        T run = type == null || machine() == null ? null : single(type);
        return run == null ? java.lang.management.ManagementFactory.getPlatformMXBean(type) : run;
    }

    @InsteadOf(value = "java.lang.management.ManagementFactory.getPlatformMXBeans", in = InsteadOf.Code.ALL)
    public static <T extends PlatformManagedObject> List<T> getPlatformMXBeans(Class<T> type) {
        if (notInARun(type)) {
            return List.of();
        }
        if (type != null && machine() != null) {
            List<?> several =
                    switch (type.getName()) {
                        case "java.lang.management.GarbageCollectorMXBean",
                                "com.sun.management.GarbageCollectorMXBean" -> getGarbageCollectorMXBeans();
                        case "java.lang.management.MemoryPoolMXBean" -> getMemoryPoolMXBeans();
                        case "java.lang.management.BufferPoolMXBean" -> machine()
                                .beans
                                .buffers(Engine.current());
                        case "java.lang.management.MemoryManagerMXBean" -> getMemoryManagerMXBeans();
                        default -> null;
                    };
            if (several != null) {
                return (List<T>) several;
            }
            T run = single(type);
            if (run != null) {
                return List.of(run);
            }
        }
        return java.lang.management.ManagementFactory.getPlatformMXBeans(type);
    }

    private static <T extends PlatformManagedObject> T single(Class<T> type) {
        PlatformManagedObject bean =
                switch (type.getName()) {
                    case "java.lang.management.RuntimeMXBean" -> getRuntimeMXBean();
                    case "java.lang.management.MemoryMXBean" -> getMemoryMXBean();
                    case "java.lang.management.ClassLoadingMXBean" -> getClassLoadingMXBean();
                    case "java.lang.management.CompilationMXBean" -> getCompilationMXBean();
                    case "java.lang.management.ThreadMXBean", "com.sun.management.ThreadMXBean" -> getThreadMXBean();
                    case "java.lang.management.OperatingSystemMXBean",
                            "com.sun.management.OperatingSystemMXBean",
                            "com.sun.management.UnixOperatingSystemMXBean" -> getOperatingSystemMXBean();
                    default -> null;
                };
        return type.isInstance(bean) ? type.cast(bean) : null;
    }
}
