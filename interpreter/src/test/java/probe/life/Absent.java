package probe.life;

import java.lang.ref.Cleaner;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.channels.FileChannel;
import java.nio.channels.Pipe;
import java.nio.channels.Selector;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Things of a JVM's that the machine may not have, each tried by a program that catches whatever it can. The machine
 * must do what a JVM does, or stop and name what is missing: never hand the program an error, a null or a zero for it.
 */
public final class Absent {
    private Absent() {}

    public interface Thing {
        Object use() throws Throwable;
    }

    public static final Map<String, Thing> ALL = new LinkedHashMap<>();

    static class Closed {
        static volatile boolean finalized;

        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {
            finalized = true;
        }
    }

    static native int ownNative();


    static {
        ALL.put("a virtual thread", () -> {
            Thread t = Thread.ofVirtual().start(() -> { });
            t.join();
            return t.isVirtual();
        });
        ALL.put("an executor of virtual threads", () -> {
            try (var e = Executors.newVirtualThreadPerTaskExecutor()) {
                return e.submit(() -> Thread.currentThread().isVirtual()).get();
            }
        });
        ALL.put("a process", () -> new ProcessBuilder("true").start().waitFor());
        ALL.put("Runtime.exec", () -> Runtime.getRuntime().exec(new String[] {"true"}).waitFor());
        ALL.put("this process", () -> ProcessHandle.current().pid() > 0);
        ALL.put("a native library", () -> {
            System.loadLibrary("nothing_by_this_name");
            return null;
        });
        ALL.put("a native method without a library", Absent::ownNative);
        ALL.put("a selector", () -> {
            try (Selector s = Selector.open()) {
                return s.selectNow();
            }
        });
        ALL.put("a pipe", () -> {
            Pipe p = Pipe.open();
            p.sink().write(ByteBuffer.wrap(new byte[] {1}));
            return p.source().read(ByteBuffer.allocate(4));
        });
        ALL.put("a GUI class", () -> new java.awt.Point(1, 2).x);
        ALL.put("a GUI toolkit", () -> java.awt.GraphicsEnvironment.isHeadless() ? "asked" : "asked");
        ALL.put("an image", () -> new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB).getRGB(0, 0));
        ALL.put("a datagram socket", () -> {
            try (DatagramSocket s = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
                return s.getLocalPort() > 0;
            }
        });
        ALL.put("a mapped file", () -> {
            Path p = Files.createTempFile("absent", null);
            Files.writeString(p, "text");
            try (FileChannel c = FileChannel.open(p, StandardOpenOption.READ)) {
                return c.map(FileChannel.MapMode.READ_ONLY, 0, 4).get(0);
            } finally {
                Files.delete(p);
            }
        });
        ALL.put("memory outside the heap", () -> ByteBuffer.allocateDirect(8).putInt(0, 7).getInt(0));
        // By reflection: a preview in JDK 21.
        ALL.put("a memory segment", () -> Class.forName("java.lang.foreign.Arena").getMethod("ofAuto").invoke(null) != null);
        ALL.put("a native linker", () -> Class.forName("java.lang.foreign.Linker").getMethod("nativeLinker").invoke(null) != null);
        ALL.put("an asynchronous file channel", () -> {
            Path p = Files.createTempFile("absent", null);
            Files.writeString(p, "text");
            try (AsynchronousFileChannel c = AsynchronousFileChannel.open(p, StandardOpenOption.READ)) {
                return c.read(ByteBuffer.allocate(4), 0).get();
            } finally {
                Files.delete(p);
            }
        });
        ALL.put("a watch service", () -> {
            try (var w = FileSystems.getDefault().newWatchService()) {
                return w.poll() == null;
            }
        });
        ALL.put("a zip file system", () -> {
            Path p = Files.createTempDirectory("absent").resolve("a.zip");
            try (var z = FileSystems.newFileSystem(URI.create("jar:" + p.toUri()), Map.of("create", "true"))) {
                return z.isOpen();
            }
        });
        ALL.put("deflate", () -> {
            var out = new java.io.ByteArrayOutputStream();
            try (var z = new java.util.zip.GZIPOutputStream(out)) {
                z.write(new byte[100]);
            }
            return new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(out.toByteArray())).readAllBytes().length;
        });
        ALL.put("a CRC", () -> {
            var c = new java.util.zip.CRC32();
            c.update(new byte[] {1, 2, 3});
            return c.getValue();
        });
        ALL.put("a time zone's rules", () -> java.time.ZonedDateTime.of(2024, 7, 1, 0, 0, 0, 0, java.time.ZoneId.of("Europe/Paris")).getOffset());
        ALL.put("a date in words", () -> java.time.LocalDate.of(2024, 2, 29).format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.FRENCH)));
        ALL.put("a number in another language", () -> java.text.NumberFormat.getInstance(java.util.Locale.GERMANY).format(1234.5));
        ALL.put("a character's name", () -> Character.getName('a'));
        ALL.put("a random UUID", () -> java.util.UUID.randomUUID().version());
        ALL.put("a secure random number", () -> new java.security.SecureRandom().nextInt(5) < 5);
        ALL.put("a cipher", () -> javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").getBlockSize());
        ALL.put("a digest", () -> java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new byte[3])));
        ALL.put("a hidden class", () -> {
            byte[] b = Absent.class.getResourceAsStream("Absent$Closed.class").readAllBytes();
            return java.lang.invoke.MethodHandles.lookup().defineHiddenClass(b, false).lookupClass().isHidden();
        });
        ALL.put("a resource of the program's own", () -> Absent.class.getResourceAsStream("Absent.class").read());
        ALL.put("a shutdown hook, taken back", () -> {
            Thread hook = new Thread(() -> { });
            Runtime.getRuntime().addShutdownHook(hook);
            return Runtime.getRuntime().removeShutdownHook(hook);
        });
        ALL.put("the memory there is", () -> Runtime.getRuntime().totalMemory() > 0 && Runtime.getRuntime().maxMemory() > 0 && Runtime.getRuntime().freeMemory() > 0);
        ALL.put("the heap as its bean tells it", () -> java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() > 0);
        ALL.put("the uptime and the start", () -> java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime() >= 0);
        ALL.put("the platform MBean server", () -> java.lang.management.ManagementFactory.getPlatformMBeanServer().getMBeanCount() > 0);
        ALL.put("an instrumentation agent", () -> Class.forName("sun.instrument.InstrumentationImpl").getDeclaredMethods().length > 0);
        ALL.put("a compiler", () -> javax.tools.ToolProvider.getSystemJavaCompiler() != null);
        ALL.put("a JFR event", () -> {
            jdk.jfr.Event e = new jdk.jfr.Event() { };
            e.begin();
            e.commit();
            return e.isEnabled();
        });
        ALL.put("a stack walker", () -> StackWalker.getInstance().walk(s -> s.findFirst().get().getMethodName().startsWith("lambda")));
        ALL.put("a var handle on a buffer", () -> (int) java.lang.invoke.MethodHandles.byteBufferViewVarHandle(int[].class, java.nio.ByteOrder.BIG_ENDIAN).get(ByteBuffer.wrap(new byte[] {0, 0, 1, 0}), 0));
        ALL.put("a method handle's combinators", () -> {
            var l = java.lang.invoke.MethodHandles.lookup();
            var concat = l.findVirtual(String.class, "concat", java.lang.invoke.MethodType.methodType(String.class, String.class));
            return (String) java.lang.invoke.MethodHandles.insertArguments(concat, 1, "b").invoke("a");
        });
        ALL.put("an HTTP client", () -> java.net.http.HttpClient.newHttpClient().version());
        ALL.put("XML", () -> javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument().createElement("a").getTagName());
        ALL.put("a logger", () -> {
            java.util.logging.Logger.getLogger("absent").fine("not shown");
            return java.util.logging.Logger.getLogger("absent").getName();
        });
        ALL.put("a security manager", () -> {
            @SuppressWarnings("removal")
            Object m = System.getSecurityManager();
            return m;
        });
        ALL.put("System.in", () -> System.in.available() >= 0);
        ALL.put("a console", () -> System.console() == null);
        ALL.put("the environment", () -> System.getenv("no such variable") == null && System.getenv() != null);
        ALL.put("a timer", () -> {
            var done = new java.util.concurrent.CountDownLatch(1);
            var t = new java.util.Timer(true);
            t.schedule(new java.util.TimerTask() {
                @Override
                public void run() {
                    done.countDown();
                }
            }, 1);
            done.await();
            t.cancel();
            return done.getCount();
        });
        ALL.put("a parallel stream", () -> java.util.stream.IntStream.range(0, 5000).parallel().sum());
        ALL.put("where a class of the program's is from", () -> Absent.class.getProtectionDomain().getCodeSource().getLocation() != null);
        ALL.put("the program's own directory", () -> new java.io.File(Absent.class.getProtectionDomain().getCodeSource().getLocation().toURI()).list().length > 0);
        ALL.put("Unsafe between two elements", () -> {
            java.lang.reflect.Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            f.setAccessible(true);
            Object unsafe = f.get(null);
            int[] two = {0, 7};
            return unsafe.getClass().getMethod("getInt", Object.class, long.class).invoke(unsafe, two, 18L);
        });
        ALL.put("an instance of an interface from a method handle", () -> java.lang.invoke.MethodHandleProxies
                .asInterfaceInstance(java.util.concurrent.Callable.class, java.lang.invoke.MethodHandles.constant(Object.class, "handled")).call());
        ALL.put("a charset of the JDK's that few use", () -> new String("\u00e9\u20ac".getBytes("windows-1252"), "windows-1252"));
        ALL.put("an Asian charset", () -> "\u4e2d".getBytes("GBK").length);
        ALL.put("a normalized text", () -> java.text.Normalizer.normalize("e\u0301", java.text.Normalizer.Form.NFC).length());
        ALL.put("a collator", () -> java.text.Collator.getInstance(java.util.Locale.FRENCH).compare("cot\u00e9", "c\u00f4te"));
        ALL.put("words of a text", () -> java.text.BreakIterator.getWordInstance().preceding(0));
        ALL.put("DecimalFormat", () -> new java.text.DecimalFormat("#,##0.00", java.text.DecimalFormatSymbols.getInstance(java.util.Locale.US)).format(1234.5));
        ALL.put("SimpleDateFormat", () -> new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date(0)).length());
        ALL.put("MessageFormat", () -> java.text.MessageFormat.format("{0} and {1}", "a", "b"));
        ALL.put("a currency", () -> java.util.Currency.getInstance("EUR").getDefaultFractionDigits());
        ALL.put("a resource bundle there isn't", () -> java.util.ResourceBundle.getBundle("no.such.Bundle"));
        ALL.put("preferences", () -> java.util.prefs.Preferences.userRoot().name());
        ALL.put("a key pair", () -> java.security.KeyPairGenerator.getInstance("RSA").getAlgorithm());
        ALL.put("a TLS context", () -> javax.net.ssl.SSLContext.getInstance("TLS").getProtocol());
        ALL.put("a page of a web server", () -> new java.net.URL("http://127.0.0.1:9/").openStream().read());
        ALL.put("Thread.stop", () -> {
            @SuppressWarnings({"deprecation", "removal"})
            Thing stop = () -> {
                new Thread(() -> { }).stop();
                return null;
            };
            return stop.use();
        });
        ALL.put("SQL's Timestamp", () -> java.sql.Timestamp.valueOf("2024-01-02 03:04:05").getNanos());
        ALL.put("a service of the JDK's", () -> java.util.ServiceLoader.load(java.nio.file.spi.FileSystemProvider.class).iterator().hasNext());
        ALL.put("annotations that are proxies", () -> FunctionalInterface.class.getAnnotation(java.lang.annotation.Retention.class).value());
        ALL.put("a network interface", () -> java.net.NetworkInterface.getNetworkInterfaces().hasMoreElements());
        ALL.put("this host's name", () -> InetAddress.getLocalHost().getHostName() != null);
        ALL.put("a multicast group", () -> InetAddress.getByName("224.0.0.1").isMulticastAddress());
        ALL.put("an IPv6 address", () -> InetAddress.getByName("::1").isLoopbackAddress());
        ALL.put("an inherited channel", () -> System.inheritedChannel() == null);
        ALL.put("the load of the machine", () -> java.lang.management.ManagementFactory.getOperatingSystemMXBean().getAvailableProcessors() > 0);
        ALL.put("the garbage collectors", () -> !java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().isEmpty());
        ALL.put("a direct handle's method", () -> java.lang.invoke.MethodHandles.lookup().revealDirect(java.lang.invoke.MethodHandles.lookup()
                .findStatic(Math.class, "abs", java.lang.invoke.MethodType.methodType(int.class, int.class))).getName());
        ALL.put("a VarHandle's handle", () -> java.lang.invoke.MethodHandles.arrayElementVarHandle(int[].class)
                .toMethodHandle(java.lang.invoke.VarHandle.AccessMode.GET).type().toString());
        ALL.put("a lambda made by hand", () -> java.lang.invoke.LambdaMetafactory.metafactory(java.lang.invoke.MethodHandles.lookup(), "run",
                java.lang.invoke.MethodType.methodType(Runnable.class), java.lang.invoke.MethodType.methodType(void.class),
                java.lang.invoke.MethodHandles.lookup().findStatic(System.class, "gc", java.lang.invoke.MethodType.methodType(void.class)),
                java.lang.invoke.MethodType.methodType(void.class)) != null);
        ALL.put("the JDK's modules", () -> java.lang.module.ModuleFinder.ofSystem().find("java.base").isPresent());
        ALL.put("the JDK's own files", () -> java.nio.file.Files.exists(java.nio.file.Path.of(java.net.URI.create("jrt:/java.base/java/lang/Object.class"))));
        ALL.put("a script engine", () -> Class.forName("javax.script.ScriptEngineManager").getConstructor().newInstance() != null);
    }

    /** Ends the JVM, so not among those that are compared. */
    public static Object exit() {
        try {
            System.exit(3);
        } catch (Throwable e) {
            return "caught " + e;
        }
        return "goes on";
    }

    /** Returns, with a hook left that a JVM would run after that. */
    public static Object leavesAHook() {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook")));
        return "returned";
    }

    public static Object unknownHost() {
        try {
            return InetAddress.getByName("example.invalid");
        } catch (java.net.UnknownHostException e) {
            return e.getMessage();
        }
    }

    /** Asks for a collection of an object that has a finalizer; a search tries it with the collection made and not made. */
    public static Object finalizer() throws InterruptedException {
        new Closed();
        for (int i = 0; i < 4 && !Closed.finalized; i++) {
            System.gc();
            Thread.sleep(10);
        }
        return Closed.finalized;
    }

    public static Object cleaner() throws InterruptedException {
        boolean[] cleaned = new boolean[1];
        Cleaner c = Cleaner.create();
        c.register(new Object(), () -> cleaned[0] = true);
        for (int i = 0; i < 4 && !cleaned[0]; i++) {
            System.gc();
            Thread.sleep(10);
        }
        return cleaned[0];
    }

    public static Object queue() throws InterruptedException {
        var q = new java.lang.ref.ReferenceQueue<Object>();
        var w = new java.lang.ref.WeakReference<>(new Object(), q);
        Thread t = new Thread(() -> {
            try {
                q.remove();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        t.start();
        Thread.sleep(10); // it waits now
        System.gc();
        return w.get() == null;
    }

    public static Object run(String name) {
        try {
            return "gives " + ALL.get(name).use();
        } catch (Throwable e) {
            return "caught " + e;
        }
    }
}
