package nz.rd.determino.internal.sandbox;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.CompilationMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import javax.management.MBeanOperationInfo;
import javax.management.StandardMBean;
import javax.management.openmbean.ArrayType;
import javax.management.openmbean.CompositeData;
import javax.management.openmbean.CompositeDataSupport;
import javax.management.openmbean.CompositeType;
import javax.management.openmbean.OpenDataException;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * The platform's management beans, as the run answers them. The JDK's own told the program the host JVM's state: its
 * process id and host name, how long it had been up (on the host's clock), how many threads it had (the JVM's own
 * included, which come and go with its JIT and its collector), its heap (reported under the default real-I/O policy,
 * and allowed), so a program that logged any of it differed from run to run. Each bean is the JDK's interface over
 * the host's bean, with what depends on the machine's state answered from the run: the process is the thread's node,
 * its clock the run's, its threads the run's, its heap the scenario's.
 *
 * <p>What a JVM shows for these varies from machine to machine, and from millisecond to millisecond on one: no test
 * could rely on the host's. The run's answers are fixed by the schedule, so a program's handling of them can be.
 */
final class ManagementBeans {
    /** The run's physical machine, as {@link OperatingSystemMXBean} tells it: the same on every host. */
    static final long MEMORY_BYTES = 16L << 30;

    private static final long NOWHERE = 0;

    /** What an answer returns for {@code null}: the run answers null, and the JDK's bean is not asked. */
    private static final Object NONE = new Object();

    private final Machine machine;
    /** Each node's beans, made when first asked for: a node's process is its own. */
    private final Map<Nodes.Node, Beans> byNode = new java.util.IdentityHashMap<>();
    /** The most threads the run has had alive at once, and how many it has started: for the thread bean. */
    private int peakThreads;

    private long startedThreads;

    ManagementBeans(Machine machine) {
        this.machine = machine;
    }

    /** One node's beans. */
    private static final class Beans {
        RuntimeMXBean runtime;
        OperatingSystemMXBean operatingSystem;
        MemoryMXBean memory;
        ClassLoadingMXBean classLoading;
        CompilationMXBean compilation;
        ThreadMXBean threads;
        List<GarbageCollectorMXBean> collectors;
        List<MemoryPoolMXBean> pools;
        List<BufferPoolMXBean> buffers;
        /** The most of the heap in use whenever the program asked, since it last said to start over. */
        long peakUsed;
    }

    private Beans of(Ctx c) {
        return byNode.computeIfAbsent(machine.world.nodes.node(c), n -> new Beans());
    }

    // ---- the beans ----

    RuntimeMXBean runtime(Ctx c) {
        Beans b = of(c);
        return b.runtime == null
                ? b.runtime = over(RuntimeMXBean.class, ManagementFactory::getRuntimeMXBean, ManagementBeans::runtime)
                : b.runtime;
    }

    ThreadMXBean threads(Ctx c) {
        Beans b = of(c);
        return b.threads == null
                ? b.threads = over(ThreadMXBean.class, ManagementFactory::getThreadMXBean, ManagementBeans::thread)
                : b.threads;
    }

    MemoryMXBean memory(Ctx c) {
        Beans b = of(c);
        return b.memory == null
                ? b.memory = over(MemoryMXBean.class, ManagementFactory::getMemoryMXBean, ManagementBeans::memory)
                : b.memory;
    }

    OperatingSystemMXBean operatingSystem(Ctx c) {
        Beans b = of(c);
        return b.operatingSystem == null
                ? b.operatingSystem = over(
                        OperatingSystemMXBean.class, ManagementFactory::getOperatingSystemMXBean, ManagementBeans::os)
                : b.operatingSystem;
    }

    ClassLoadingMXBean classLoading(Ctx c) {
        Beans b = of(c);
        return b.classLoading == null
                ? b.classLoading = over(
                        ClassLoadingMXBean.class, ManagementFactory::getClassLoadingMXBean, ManagementBeans::classes)
                : b.classLoading;
    }

    CompilationMXBean compilation(Ctx c) {
        Beans b = of(c);
        return b.compilation == null
                ? b.compilation =
                        over(CompilationMXBean.class, ManagementFactory::getCompilationMXBean, ManagementBeans::compile)
                : b.compilation;
    }

    List<GarbageCollectorMXBean> collectors(Ctx c) {
        Beans b = of(c);
        if (b.collectors == null) {
            GarbageCollectorMXBean young = over(
                    GarbageCollectorMXBean.class,
                    () -> ManagementFactory.getGarbageCollectorMXBeans().get(0),
                    ManagementBeans::young);
            b.collectors = List.of(young);
        }
        return b.collectors;
    }

    /** One pool, the run's heap: the host's are its collector's and its JIT's. */
    List<MemoryPoolMXBean> pools(Ctx c) {
        Beans b = of(c);
        if (b.pools == null) {
            MemoryPoolMXBean heap = over(
                    MemoryPoolMXBean.class,
                    () -> ManagementFactory.getMemoryPoolMXBeans().get(0),
                    ManagementBeans::pool);
            b.pools = List.of(heap);
        }
        return b.pools;
    }

    List<BufferPoolMXBean> buffers(Ctx c) {
        Beans b = of(c);
        if (b.buffers == null) {
            b.buffers = List.of(buffers("direct"), buffers("mapped"));
        }
        return b.buffers;
    }

    private static BufferPoolMXBean buffers(String name) {
        return over(
                BufferPoolMXBean.class,
                () -> ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)
                        .get(0),
                (run, c, node, method, args) -> switch (method) {
                    case "getName" -> name;
                    case "getObjectName" -> new javax.management.ObjectName("java.nio:type=BufferPool,name=" + name);
                        // The host's count its own buffers and every run's. The run keeps no count: -1 says so.
                    case "getCount", "getTotalCapacity" -> 0L;
                    case "getMemoryUsed" -> -1L;
                    default -> null;
                });
    }

    // ---- what the run answers ----

    private Object runtime(Ctx c, Nodes.Node node, String method, Object[] args) {
        return switch (method) {
            case "getName" -> node.pid + "@" + node.host;
            case "getPid" -> node.pid;
            case "getStartTime" -> TimeRt.currentTimeMillis()
                    + (node.startedNanos - machine.time.nanoTime(c)) / 1_000_000;
            case "getUptime" -> Math.max(0, (machine.time.nanoTime(c) - node.startedNanos) / 1_000_000);
            case "getInputArguments" -> List.of();
            case "getSystemProperties" -> properties(node);
            case "getClassPath" -> node.initialProperties.getProperty("java.class.path", "");
            case "getLibraryPath" -> "";
            case "isBootClassPathSupported" -> false;
            case "getBootClassPath" -> throw new UnsupportedOperationException(
                    "Boot class path mechanism is not supported");
            default -> null;
        };
    }

    /** The run's system properties as the JDK's bean gives them: a copy, Strings only, sorted. */
    private static Map<String, String> properties(Nodes.Node node) {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<Object, Object> e : node.propertiesNow().entrySet()) {
            if (e.getValue() instanceof String s) {
                out.put((String) e.getKey(), s);
            }
        }
        return out;
    }

    private Object thread(Ctx c, Nodes.Node node, String method, Object[] args) {
        // What reads how many threads there are reads what any thread may change: a step, as Thread.activeCount is.
        return switch (method) {
            case "getThreadCount" -> live(c).size();
            case "getDaemonThreadCount" -> (int)
                    live(c).stream().filter(Thread::isDaemon).count();
            case "getPeakThreadCount" -> {
                live(c);
                yield peakThreads;
            }
            case "getTotalStartedThreadCount" -> {
                machine.engine().unseen(Op.use("count the threads started", Op.ANYTHING));
                yield machine.threads.startedSoFar();
            }
            case "resetPeakThreadCount" -> {
                peakThreads = 0;
                live(c);
                yield NONE;
            }
                // Which threads there are, and what each is doing: the host's were the JVM's own and the run's
                // carriers.
            case "getAllThreadIds" -> platform(c)
                    .mapToLong(t -> machine.threads.threadId(c, t))
                    .toArray();
            case "dumpAllThreads" -> infos(
                    c, platform(c).toList(), args.length > 2 ? depth(args[2]) : Integer.MAX_VALUE);
            case "getThreadInfo" -> threadInfo(c, args);
            case "isCurrentThreadCpuTimeSupported",
                    "isThreadCpuTimeSupported",
                    "isThreadCpuTimeEnabled",
                    "isObjectMonitorUsageSupported",
                    "isSynchronizerUsageSupported",
                    "isThreadContentionMonitoringSupported",
                    "isThreadContentionMonitoringEnabled",
                    "isThreadAllocatedMemorySupported",
                    "isThreadAllocatedMemoryEnabled" -> false;
            case "setThreadCpuTimeEnabled",
                    "setThreadContentionMonitoringEnabled",
                    "setThreadAllocatedMemoryEnabled" -> NONE;
            case "getCurrentThreadCpuTime",
                    "getCurrentThreadUserTime",
                    "getThreadCpuTime",
                    "getThreadUserTime",
                    "getThreadAllocatedBytes",
                    "getCurrentThreadAllocatedBytes",
                    "getTotalThreadAllocatedBytes" -> args != null && args[0] instanceof long[] ids
                    ? java.util.Arrays.stream(ids).map(id -> -1L).toArray()
                    : (Object) (-1L);
            case "findDeadlockedThreads",
                    "findMonitorDeadlockedThreads" -> NONE; // No deadlock: the run's own would say.
            default -> null;
        };
    }

    /** The live platform threads: the bean leaves out virtual ones. */
    private java.util.stream.Stream<Thread> platform(Ctx c) {
        return live(c).stream().filter(t -> !VirtualThreads.isVirtual(t));
    }

    private static int depth(Object maxDepth) {
        int depth = (Integer) maxDepth;
        if (depth < 0) {
            throw new IllegalArgumentException("Invalid maxDepth parameter: " + depth);
        }
        return depth;
    }

    /** {@code getThreadInfo}, of one id or several, with no stack unless asked; null for one that isn't a live thread's. */
    private Object threadInfo(Ctx c, Object[] args) {
        boolean one = args[0] instanceof Long;
        long[] ids = one ? new long[] {(Long) args[0]} : (long[]) args[0];
        int depth = args.length == 1
                ? 0
                : args.length == 2 ? depth(args[1]) : args.length == 3 ? Integer.MAX_VALUE : depth(args[3]);
        for (long id : ids) {
            if (id <= 0) {
                throw new IllegalArgumentException("Invalid thread ID parameter: " + id);
            }
        }
        Map<Long, Thread> byId = new java.util.HashMap<>();
        platform(c).forEach(t -> byId.put(machine.threads.threadId(c, t), t));
        ThreadInfo[] infos =
                infos(c, java.util.Arrays.stream(ids).mapToObj(byId::get).toList(), depth);
        return !one ? infos : infos[0] == null ? NONE : infos[0];
    }

    private ThreadInfo[] infos(Ctx c, List<Thread> threads, int depth) {
        return threads.stream().map(t -> t == null ? null : info(c, t, depth)).toArray(ThreadInfo[]::new);
    }

    /**
     * What the bean says of a thread, without the locks it holds or waits for ({@code isObjectMonitorUsageSupported} says
     * so). A JVM that said so would throw if asked for the locks; this leaves them out, since a harness that dumps the
     * threads of a stuck test asks for them without looking first (the JSR-166 TCK's). {@link ThreadInfo} has no public constructor: it is made from its open-data form.
     */
    private ThreadInfo info(Ctx c, Thread t, int depth) {
        CompositeType type = InfoType.THREAD;
        List<StackTraceElement> stack = java.util.Arrays.stream(machine.threads.stackTrace(c, t))
                .filter(f -> !(f.getClassName().equals("java.lang.Thread")
                        && f.getMethodName().equals("getStackTrace")))
                .limit(depth)
                .toList();
        CompositeType frame = (CompositeType) ((ArrayType<?>) type.getType("stackTrace")).getElementOpenType();
        Map<String, Object> values = new java.util.HashMap<>();
        for (String key : type.keySet()) {
            values.put(key, null);
        }
        Ctx of = machine.threads.ctxOf.get(t);
        values.putAll(Map.of(
                "threadId", machine.threads.threadId(c, t),
                "threadName", t.getName(),
                "threadState", (of == null || of == c ? Thread.State.RUNNABLE : machine.threads.stateOf(c, of)).name(),
                "stackTrace", stack.stream().map(f -> frame(frame, f)).toArray(CompositeData[]::new)));
        values.putAll(Map.of(
                "blockedTime",
                -1L,
                "blockedCount",
                0L,
                "waitedTime",
                -1L,
                "waitedCount",
                0L,
                "lockOwnerId",
                -1L,
                "suspended",
                false,
                "inNative",
                false,
                "daemon",
                t.isDaemon(),
                "priority",
                t.getPriority()));
        values.put("lockedMonitors", new CompositeData[0]);
        values.put("lockedSynchronizers", new CompositeData[0]);
        return ThreadInfo.from(data(type, values));
    }

    private static CompositeData frame(CompositeType type, StackTraceElement f) {
        Map<String, Object> values = new java.util.HashMap<>();
        values.put("classLoaderName", f.getClassLoaderName());
        values.put("moduleName", f.getModuleName());
        values.put("moduleVersion", f.getModuleVersion());
        values.put("className", f.getClassName());
        values.put("methodName", f.getMethodName());
        values.put("fileName", f.getFileName());
        values.put("lineNumber", f.getLineNumber());
        values.put("nativeMethod", f.isNativeMethod());
        return data(type, values);
    }

    private static CompositeData data(CompositeType type, Map<String, Object> values) {
        try {
            return new CompositeDataSupport(type, values);
        } catch (OpenDataException e) {
            throw new IllegalStateException("this JDK's ThreadInfo has a form of its own", e);
        }
    }

    /** The open-data form of this JDK's {@link ThreadInfo}, as the bean's own description gives it; read when first needed. */
    private static final class InfoType {
        static final CompositeType THREAD = read();

        private static CompositeType read() {
            for (MBeanOperationInfo op : new StandardMBean(
                            ManagementFactory.getThreadMXBean(), ThreadMXBean.class, true)
                    .getMBeanInfo()
                    .getOperations()) {
                if (op.getName().equals("getThreadInfo")
                        && op.getDescriptor().getFieldValue("openType") instanceof CompositeType type) {
                    return type;
                }
            }
            throw new IllegalStateException("no form of ThreadInfo in ThreadMXBean's description");
        }
    }

    /** The run's live threads, and the most there have been at once ({@code getPeakThreadCount}). */
    private List<Thread> live(Ctx c) {
        List<Thread> live = machine.threads.liveThreads(c);
        peakThreads = Math.max(peakThreads, live.size());
        return live;
    }

    private Object memory(Ctx c, Nodes.Node node, String method, Object[] args) {
        return switch (method) {
            case "getHeapMemoryUsage" -> heapUsage(machine.heap.used());
            case "getNonHeapMemoryUsage" -> new MemoryUsage(-1, 0, 0, -1);
            case "getObjectPendingFinalizationCount" -> 0;
            case "isVerbose" -> false;
            case "setVerbose" -> NONE; // The host's collector's log, whoever runs next.
            default -> notifications(method);
        };
    }

    /** No heap of a size, no measure of it: 0 in use and nothing else defined (a JVM's host numbers are not the run's). */
    private MemoryUsage heapUsage(long used) {
        long heap = machine.config.options().heap();
        return new MemoryUsage(-1, used, heap > 0 ? heap : used, heap > 0 ? heap : -1);
    }

    /** A bean's notifications: the run sends none, and the host's are of its own memory, on its own threads. */
    private static Object notifications(String method) {
        return switch (method) {
            case "addNotificationListener", "removeNotificationListener" -> NONE;
            case "getNotificationInfo" -> new javax.management.MBeanNotificationInfo[0];
            default -> null;
        };
    }

    private Object pool(Ctx c, Nodes.Node node, String method, Object[] args) {
        Beans b = of(c);
        return switch (method) {
            case "getName" -> "Determino";
            case "getObjectName" -> name("MemoryPool");
            case "getType" -> MemoryType.HEAP;
            case "isValid" -> true;
            case "getMemoryManagerNames" -> new String[] {"Determino"};
            case "getUsage", "getPeakUsage", "resetPeakUsage" -> {
                long used = machine.heap.used();
                b.peakUsed = method.equals("resetPeakUsage") ? used : Math.max(b.peakUsed, used);
                yield method.equals("resetPeakUsage") ? NONE : heapUsage(method.equals("getUsage") ? used : b.peakUsed);
            }
            case "getCollectionUsage" -> NONE; // As of a pool that doesn't say.
            case "isUsageThresholdSupported", "isCollectionUsageThresholdSupported" -> false;
            default -> {
                if (method.contains("CollectionUsageThreshold")) {
                    throw new UnsupportedOperationException("CollectionUsage threshold is not supported");
                }
                if (method.contains("UsageThreshold")) {
                    throw new UnsupportedOperationException("Usage threshold is not supported");
                }
                yield null;
            }
        };
    }

    private static javax.management.ObjectName name(String type) {
        try {
            return new javax.management.ObjectName("java.lang:type=" + type + ",name=Determino");
        } catch (javax.management.MalformedObjectNameException e) {
            throw new IllegalStateException(e);
        }
    }

    private Object os(Ctx c, Nodes.Node node, String method, Object[] args) {
        return switch (method) {
            case "getAvailableProcessors" -> machine.config.jvm().processors();
            case "getName" -> node.initialProperties.getProperty("os.name");
            case "getArch" -> node.initialProperties.getProperty("os.arch");
            case "getVersion" -> node.initialProperties.getProperty("os.version");
                // An idle machine; and as for a thread's CPU time, no measure of the process's.
            case "getSystemLoadAverage", "getCpuLoad", "getSystemCpuLoad", "getProcessCpuLoad" -> 0.0;
            case "getProcessCpuTime" -> -1L;
            case "getTotalMemorySize", "getTotalPhysicalMemorySize" -> MEMORY_BYTES;
            case "getFreeMemorySize", "getFreePhysicalMemorySize" -> MEMORY_BYTES / 2;
            case "getOpenFileDescriptorCount" -> 3L; // Its standard streams: the run's files and sockets take none.
            case "getMaxFileDescriptorCount" -> 1L << 20;
            case "getTotalSwapSpaceSize", "getFreeSwapSpaceSize" -> 0L;
            case "getCommittedVirtualMemorySize" -> MEMORY_BYTES / 16;
            default -> null;
        };
    }

    private Object classes(Ctx c, Nodes.Node node, String method, Object[] args) {
        return switch (method) {
                // The classes of the run's loader: the program's, and the copies. Not the JDK's thousands, which are
                // the host's and differ from one JDK to the next.
            case "getLoadedClassCount" -> node.loader.defined.size();
            case "getTotalLoadedClassCount" -> (long) node.loader.defined.size();
            case "getUnloadedClassCount" -> 0L;
            case "isVerbose" -> false;
            case "setVerbose" -> NONE;
            default -> null;
        };
    }

    private Object compile(Ctx c, Nodes.Node node, String method, Object[] args) {
        return switch (method) {
            case "getTotalCompilationTime" -> 0L; // The host's JIT and its time are not the run's.
            case "isCompilationTimeMonitoringSupported" -> false;
            default -> null;
        };
    }

    private Object young(Ctx c, Nodes.Node node, String method, Object[] args) {
        return switch (method) {
            case "getName" -> "Determino";
            case "getCollectionCount" -> (long) node.jvm().collections;
            case "getCollectionTime" -> 0L;
            case "getObjectName" -> name("GarbageCollector");
            case "getMemoryPoolNames" -> new String[] {"Determino"};
            case "isValid" -> true;
            case "getLastGcInfo" -> NONE; // As before the first.
            default -> notifications(method);
        };
    }

    // ---- over the JDK's bean ----

    /** The JDK bean's own type as a program sees it: every interface its class has that this loader can name ({@code com.sun.management}'s too, which a program casts to). */
    static Class<?>[] interfaces(Class<?> host) {
        List<Class<?>> out = new java.util.ArrayList<>();
        java.util.Set<Class<?>> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Class<?> k = host; k != null; k = k.getSuperclass()) {
            for (Class<?> i : k.getInterfaces()) {
                add(i, out, seen);
            }
        }
        if (seen.contains(com.sun.management.OperatingSystemMXBean.class)) {
            // The run's machine is Linux, on Windows too, whose JDK's own bean isn't this.
            add(com.sun.management.UnixOperatingSystemMXBean.class, out, seen);
        }
        if (out.isEmpty()) {
            throw new IllegalStateException(host.getClass() + ": no interface to stand over");
        }
        return out.toArray(Class<?>[]::new);
    }

    private static void add(Class<?> i, List<Class<?>> out, java.util.Set<Class<?>> seen) {
        if (!seen.add(i)) {
            return;
        }
        try {
            if (Class.forName(i.getName(), false, ManagementBeans.class.getClassLoader()) == i) {
                out.add(i); // Public, and exported: a proxy can be made over it.
            }
        } catch (ClassNotFoundException | LinkageError e) {
            // sun.management's own, not exported: nothing of the program's can call it.
        }
        for (Class<?> s : i.getInterfaces()) {
            add(s, out, seen);
        }
    }

    @FunctionalInterface
    private interface Answer {
        Object answer(ManagementBeans run, Ctx c, Nodes.Node node, String method, Object[] args) throws Throwable;
    }

    /**
     * A bean of {@code type} over the JDK's {@code host}: a method the run answers ({@code answer} returns something
     * other than null) gets that; any other goes to the JDK's, with what that reads of the machine reported under the
     * real-I/O policy. Each call is answered for the thread that makes it: its run, its node, its clock. The thread
     * that first asked for the bean may have ended; a call off the run's threads gets the JDK's answer.
     */
    private static <T> T over(Class<T> type, Supplier<T> jdks, Answer answer) {
        // Made once per JVM, reading files of the machine's as it is: no part of the run that asks first.
        boolean hidden = HostRt.ioHidden();
        T host;
        try {
            host = jdks.get();
        } finally {
            HostRt.ioShown(hidden);
        }
        return (T) Proxy.newProxyInstance(
                ManagementBeans.class.getClassLoader(), interfaces(host.getClass()), (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return method.invoke(host, args);
                    }
                    try {
                        Ctx c = Engine.current();
                        Machine m = c == null ? null : Machine.of(c);
                        Nodes.Node node = m == null ? null : m.world.nodes.node(c);
                        Object run = node == null ? null : answer.answer(m.beans, c, node, method.getName(), args);
                        return run == null ? method.invoke(host, args) : run == NONE ? null : run;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
