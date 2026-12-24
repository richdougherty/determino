package examples.env;

/**
 * JDK code that ends in a native method jdk-natives.txt says touches the outside world (PROCESS, FILES), reached
 * through an API the sandbox has no stand-in for: each should be refused where the program reaches it.
 */
public final class Natives {
    private Natives() {}

    /** ProcessImpl.forkAndExec: a real process on the host. */
    public static String process() throws Exception {
        Process p = new ProcessBuilder("true").start();
        return "exit " + p.waitFor();
    }

    /** HotSpotDiagnostic.dumpHeap0: a file on the host's disk. */
    public static String heapDump(String file) throws Exception {
        jvm().dumpHeap(file, true);
        return "dumped";
    }

    /** Flag.setStringValue: the host JVM's own flag, for every run after this one. */
    public static String jvmFlag() {
        jvm().setVMOption("HeapDumpPath", "/tmp/of-a-run");
        return "set";
    }

    private static com.sun.management.HotSpotDiagnosticMXBean jvm() {
        return java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
    }

    /** The JDK's tools, of modules that the application's loader defines, as it does determino. */
    public static String jar(String file, String dir) {
        return "" + java.util.spi.ToolProvider.findFirst("jar").orElseThrow().run(System.out, System.err, "cf", file, "-C", dir, ".");
    }

    public static String javac(String source, String dir) {
        return "" + javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir, source);
    }

    public static String attach() {
        return "" + com.sun.tools.attach.VirtualMachine.list().size();
    }

    /** From memory to memory, as a template engine or a script does it: reads the JDK and the class path alone. */
    public static String javacInMemory() throws Exception {
        var compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        var source = new javax.tools.SimpleJavaFileObject(
                java.net.URI.create("string:///A.java"), javax.tools.JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return "class A extends java.util.ArrayList<String> {}";
            }
        };
        var bytes = new java.io.ByteArrayOutputStream();
        var made = new javax.tools.SimpleJavaFileObject(
                java.net.URI.create("mem:///A.class"), javax.tools.JavaFileObject.Kind.CLASS) {
            @Override
            public java.io.OutputStream openOutputStream() {
                return bytes;
            }
        };
        var files = new javax.tools.ForwardingJavaFileManager<javax.tools.JavaFileManager>(
                compiler.getStandardFileManager(null, null, null)) {
            @Override
            public javax.tools.JavaFileObject getJavaFileForOutput(
                    Location location, String name, javax.tools.JavaFileObject.Kind kind, javax.tools.FileObject sibling) {
                return made;
            }
        };
        boolean compiled = compiler.getTask(null, files, null, java.util.List.of("-proc:none"), null, java.util.List.of(source))
                .call();
        return compiled + " " + (bytes.size() > 100);
    }

    /** A ZipFile opens its file through the JDK's own code (ZipFile$Source, RandomAccessFile.open0). */
    public static String zipFile() throws Exception {
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile("/home/guest/natives.zip")) {
            return "opened " + z.size();
        }
    }
}
