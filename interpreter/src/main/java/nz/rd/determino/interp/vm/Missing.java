package nz.rd.determino.interp.vm;

/**
 * What a native method without a model is for, in the words of a program that uses the JDK: it called
 * ProcessBuilder.start and has never heard of ProcessImpl.forkAndExec.
 */
final class Missing {
    private Missing() {}

    static final String WINDOWS_FILES = "java.nio.file on a Windows machine (its JDK's classes are the ones stepped; java.io's files work)";

    /** The start of a native's name, and what a program was doing when it came there. The first that fits. */
    private static final String[][] WORDS = {
        {"java/lang/ProcessImpl.", "starting a process"},
        {"java/lang/ProcessHandleImpl.", "asking about processes (ProcessHandle)"},
        {"java/lang/Runtime.freeMemory", "asking how much memory is free (Runtime.freeMemory)"},
        {"java/lang/Runtime.totalMemory", "asking how much memory the JVM has (Runtime.totalMemory)"},
        {"java/lang/ref/Finalizer.", "finalizers"},
        {"java/util/zip/Deflater.", "compressing (java.util.zip)"},
        {"java/util/zip/Inflater.", "reading what is compressed (java.util.zip)"},
        {"java/net/NetworkInterface.", "asking for the network's interfaces (NetworkInterface)"},
        {"sun/net/dns/", "asking a name server (DNS)"},
        {"sun/nio/ch/EPoll", "waiting for channels with a Selector"},
        {"sun/nio/ch/KQueue", "waiting for channels with a Selector"},
        {"sun/nio/ch/WEPoll", "waiting for channels with a Selector"},
        {"sun/nio/ch/IOUtil.fdLimit", "waiting for channels with a Selector"},
        {"sun/nio/ch/IOUtil.makePipe", "a java.nio.channels.Pipe, or a Selector"},
        {"sun/nio/ch/FileKey.", "locking a file (FileChannel.lock)"},
        {"sun/nio/ch/DatagramChannelImpl.", "datagrams (UDP)"},
        {"sun/nio/ch/DatagramDispatcher.", "datagrams (UDP)"},
        {"sun/nio/ch/UnixFileDispatcherImpl.map0", "mapping a file into memory (FileChannel.map)"},
        {"sun/nio/ch/FileDispatcherImpl.transferTo0", "FileChannel.transferTo"},
        {"sun/nio/fs/WindowsNativeDispatcher.", WINDOWS_FILES},
        {"sun/nio/fs/LinuxWatchService.", "watching a directory (WatchService)"},
        {"sun/nio/fs/MacOSXFileSystemProvider.", "a file system's own ways on macOS"},
        {"jdk/internal/misc/Unsafe.allocateMemory0", "memory outside the heap (a direct ByteBuffer, for one)"},
        {"jdk/internal/misc/Unsafe.setMemory0", "memory outside the heap (a direct ByteBuffer, for one)"},
        {"jdk/internal/misc/Unsafe.freeMemory0", "memory outside the heap (a direct ByteBuffer, for one)"},
        {"jdk/internal/vm/ForeignLinkerSupport.", "the foreign function and memory API (java.lang.foreign)"},
        {"jdk/internal/foreign/", "the foreign function and memory API (java.lang.foreign)"},
        {"jdk/internal/loader/NativeLibrar", "loading a native library (System.loadLibrary)"},
        {"jdk/internal/loader/RawNativeLibraries.", "loading a native library (System.loadLibrary)"},
        {"jdk/internal/vm/Continuation.", "a virtual thread's own workings (Continuation)"},
        {"jdk/internal/vm/VMSupport.", "attaching to a JVM"},
        {"jdk/jfr/", "Flight Recorder (jdk.jfr)"},
        {"com/sun/management/", "what the JVM's beans tell of the machine (com.sun.management)"},
        {"sun/management/", "what the JVM's beans tell of it (java.lang.management)"},
        {"java/awt/", "windows and pictures (java.awt)"},
        {"sun/awt/", "windows and pictures (java.awt)"},
        {"sun/java2d/", "windows and pictures (java.awt)"},
        {"sun/font/", "fonts (java.awt)"},
        {"java/util/prefs/", "preferences (java.util.prefs)"},
    };

    /** What is missing, and in brackets the native method the machine has no model of. */
    static String words(String owner, String name, String desc) {
        String key = owner + "." + name;
        for (String[] w : WORDS) {
            if (key.startsWith(w[0])) {
                return w[1] + " (native " + key + desc + ")";
            }
        }
        return "the native method " + owner.replace('/', '.').replace('$', '.') + "." + name + " (native " + key + desc + ")";
    }
}
