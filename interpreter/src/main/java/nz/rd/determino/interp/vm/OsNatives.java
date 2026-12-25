package nz.rd.determino.interp.vm;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.os.FileSystem;
import nz.rd.determino.interp.os.FileSystem.How;
import nz.rd.determino.interp.os.FileSystem.Refused;
import nz.rd.determino.interp.os.PathRules;
import nz.rd.determino.interp.sched.Sleep.Footprint;

/**
 * The boundary to the operating system for java.io and for the system's facts: what the JDK's natives ask goes to the
 * run's own {@code os}, never to the host's. The JDK's bytecode above these natives runs as it is. What an operation
 * does, and whether it is refused, is the {@code os} package's to say; here is only the passing of arguments and
 * results, each read from and written to the heap through the processor as the calling thread would see it, and the
 * naming of the exception the JDK's native would throw. (java.nio's part is {@link NioFileNatives}.)
 *
 * <p>Every file operation is a scheduled step. What it touches is the file it works on (as a place numbered by the
 * file) and, if it works by name or may change what a crash leaves of names, the names (one place for all of them).
 * A place of the power failing touches everything.
 *
 * <p>The java.io classes stepped are those of the JDK image the referee itself runs on: the Unix ones. For a system
 * whose own class differs (see os.Windows), the path methods of java.io.UnixFileSystem are given the system's path
 * rules in place of their bodies, and java.nio.file ends the run by name.
 *
 * <p>Bodies replaced by models, each with its reason where it is registered: UnixFileSystem.&lt;init&gt;,
 * SharedSecrets.ensureClassInitialized, FileCleanable.register, SecureRandom's constructor and nextBytes, and on
 * Windows UnixFileSystem's normalize, prefixLength, resolve, getDefaultParent, compare and hashCode.
 *
 * <p>Also here, the referee's services for programs: {@code Power.mayFail} (a "crash" choice: no crash, or one of the
 * states the file system says a crash may leave) and {@code WallClock.mayJump} (a "wall-clock" choice: left, forward,
 * back).
 *
 * <p>Not here: descriptors closed by a cleaner when forgotten (a descriptor not closed stays open), permissions
 * (setting them ends the run by name), free space, standard input.
 */
final class OsNatives {
    private final Machine vm;

    private OsNatives(Machine vm) {
        this.vm = vm;
    }

    /** A file operation: the model's result, or its refusal. */
    interface FileOp {
        Object run(GuestThread t, Object[] a) throws Refused;
    }

    interface Touches {
        Footprint of(GuestThread t, Object[] a);
    }

    private static final boolean WINDOWS_JDK = ClassSource.jdkHas("java/io/WinNTFileSystem");
    /** The class behind java.io.File, whose natives have the same names in both. */
    private static final String JAVA_IO = WINDOWS_JDK ? "java/io/WinNTFileSystem." : "java/io/UnixFileSystem.";

    /** The files as a holder of places, for what a step touches: no object of the program's has this number. */
    static final long FILES = -0x46494c45L;
    static final int NAMES = 0;

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        OsNatives os = new OsNatives(vm);
        os.register(reg);
        NioFileNatives.register(vm, os, reg);
    }

    /** An environment as Windows hands it over: each "name=value" ended by a zero, and a zero after the last. */
    static String environmentBlock(java.util.Map<String, String> environment) {
        StringBuilder b = new StringBuilder();
        new java.util.TreeMap<>(environment).forEach((name, value) -> b.append(name).append('=').append(value).append('\0'));
        return b.append('\0').toString();
    }

    /** A directory as a Windows JDK's Path takes it: "/run" is "C:\\run" there; one with a drive stays as it is. */
    static String windowsDirectory(String directory) {
        return directory.startsWith("/") ? "C:" + directory.replace('/', '\\') : directory;
    }

    /** An operation on an open file alone. */
    Footprint descriptor(int fd) {
        return Footprint.of(FILES, (int) vm.os.files.fileOf(fd), true);
    }

    /** An operation that goes by a name and may change names, or what is stored of them. */
    Footprint names(String path) {
        FileSystem.Facts f = path == null ? null : vm.os.files.facts(path);
        Footprint names = Footprint.of(FILES, NAMES, true);
        return f == null ? names : names.and(FILES, (int) f.id(), true);
    }

    /** An operation that only looks a name up. */
    Footprint looks(String path) {
        FileSystem.Facts f = vm.os.files.facts(path);
        Footprint names = Footprint.of(FILES, NAMES, false);
        return f == null ? names : names.and(FILES, (int) f.id(), false);
    }

    /** Registers a file operation that throws {@code refusal} with the system's words when the model refuses. */
    void file(BiConsumer<String, Natives.Model> reg, String key, String refusal, Touches touches, FileOp op) {
        reg.accept(key, (t, a) -> {
            if (!vm.visible(t, touches.of(t, a))) {
                return Natives.RETRY;
            }
            try {
                return op.run(t, a);
            } catch (Refused e) {
                vm.throwNew(t, refusal, vm.os.says(e.why));
                return null;
            }
        });
    }

    /** The same for a java.io stream, whose natives look at their arguments, and whether the stream is open, before the system is asked. */
    private void stream(BiConsumer<String, Natives.Model> reg, String key, FileOp op) {
        boolean bytes = key.contains("([BII");
        reg.accept(key, (t, a) -> {
            if (bytes && a[1] == null) {
                vm.throwNew(t, "java/lang/NullPointerException", null);
                return null;
            }
            if (bytes && ((Integer) a[2] < 0 || (Integer) a[3] < 0 || (Integer) a[3] > ((Arr) a[1]).length - (Integer) a[2])) {
                vm.throwNew(t, "java/lang/IndexOutOfBoundsException", null);
                return null;
            }
            if (bytes && (Integer) a[3] == 0) {
                return key.endsWith("V") ? null : (Object) 0;
            }
            int fd = descriptor(t, (Obj) a[0]);
            if (fd == -1) {
                vm.throwNew(t, "java/io/IOException", "Stream Closed");
                return null;
            }
            if (!vm.visible(t, descriptor(fd))) {
                return Natives.RETRY;
            }
            try {
                return op.run(t, a);
            } catch (Refused e) {
                vm.throwNew(t, "java/io/IOException", vm.os.says(e.why));
                return null;
            }
        });
    }

    /** Registers an open by name: refused, it throws FileNotFoundException naming the file, as java.io's natives do. */
    private void open(BiConsumer<String, Natives.Model> reg, String key, FileOp op) {
        reg.accept(key, (t, a) -> {
            String path = string(t, a[1]);
            if (!vm.visible(t, names(path))) {
                return Natives.RETRY;
            }
            try {
                return op.run(t, a);
            } catch (Refused e) {
                vm.throwNew(t, "java/io/FileNotFoundException", path + " (" + vm.os.says(e.why) + ")");
                return null;
            }
        });
    }

    /** Registers one of java.io.File's questions, whose answer to a refusal is false, 0 or null. */
    private void asked(BiConsumer<String, Natives.Model> reg, String key, boolean changes, FileOp op) {
        reg.accept(key, (t, a) -> {
            String path = a[1] instanceof Obj o && !o.klass.name.equals("java/lang/String") ? path(t, o) : string(t, a[1]);
            if (!vm.visible(t, changes ? names(path) : looks(path))) {
                return Natives.RETRY;
            }
            try {
                return op.run(t, a);
            } catch (Refused e) {
                return key.endsWith(";") ? null : key.endsWith("J") ? (Object) 0L : 0;
            }
        });
    }

    private void register(BiConsumer<String, Natives.Model> reg) {
        checksums(reg);
        String io = "java/io/IOException";
        String out = "java/io/FileOutputStream.";
        String in = "java/io/FileInputStream.";
        String raf = "java/io/RandomAccessFile.";
        String fs = JAVA_IO;
        Touches ofStream = (t, a) -> descriptor(descriptor(t, (Obj) a[0]));

        reg.accept(fs + "initIDs()V", (t, a) -> null);
        // In place of its body, which reads the JDK's start-up property table (not built here): the same three facts, from the run's operating system.
        reg.accept(fs + "<init>()V", (t, a) -> {
            Obj o = (Obj) a[0];
            vm.setField(o, "slash", (int) vm.os.paths().separator());
            vm.setField(o, WINDOWS_JDK ? "semicolon" : "colon", (int) vm.os.pathSeparator());
            if (WINDOWS_JDK) {
                vm.setField(o, "altSlash", (int) '/');
            }
            vm.setField(o, "userDir", vm.intern(vm.os.workingDirectory()));
            return null;
        });
        // In place of its body, which initializes the class through a method handle lookup: the same, by the machine.
        reg.accept("jdk/internal/access/SharedSecrets.ensureClassInitialized(Ljava/lang/Class;)V", (t, a) -> vm.ensureInit(t, (Klass) ((Obj) a[0]).vmData) ? null : Natives.RETRY);
        reg.accept(out + "initIDs()V", (t, a) -> null);
        reg.accept(in + "initIDs()V", (t, a) -> null);
        reg.accept(raf + "initIDs()V", (t, a) -> null);
        reg.accept("java/io/FileDescriptor.initIDs()V", (t, a) -> null);
        reg.accept("java/io/FileDescriptor.getHandle(I)J", (t, a) -> -1L);
        reg.accept("java/io/FileDescriptor.getAppend(I)Z", (t, a) -> vm.os.files.appends((Integer) a[0]) ? 1 : 0);
        // In place of its body, which would start the JDK's cleaner thread: a descriptor that is forgotten stays open.
        reg.accept("java/io/FileCleanable.register(Ljava/io/FileDescriptor;)V", (t, a) -> null);

        // java.io's streams open without leave for others to delete (files.md M12): the last flag.
        open(reg, out + "open0(Ljava/lang/String;Z)V", (t, a) -> {
            boolean append = (Integer) a[2] != 0;
            setDescriptor(t, (Obj) a[0], vm.os.files.open(string(t, a[1]), new How(false, true, true, false, !append, append, false, false)));
            setField(t, (Obj) field(t, (Obj) a[0], "fd"), "append", append ? 1 : 0);
            return null;
        });
        open(reg, in + "open0(Ljava/lang/String;)V", (t, a) -> {
            int fd = vm.os.files.open(string(t, a[1]), How.READ);
            if (vm.os.files.isDirectory(fd)) {
                vm.os.files.close(fd);
                throw new Refused(FileSystem.Why.IS_A_DIRECTORY);
            }
            setDescriptor(t, (Obj) a[0], fd);
            return null;
        });
        // The mode's bits are RandomAccessFile's own: 1 read only, 2 read and write, 4 "rws", 8 "rwd" (M4: each write is also a sync).
        open(reg, raf + "open0(Ljava/lang/String;I)V", (t, a) -> {
            int mode = (Integer) a[2];
            boolean write = (mode & 2) != 0;
            int fd = vm.os.files.open(string(t, a[1]), new How(true, write, write, false, false, false, (mode & 12) != 0, false));
            if (vm.os.files.isDirectory(fd)) {
                vm.os.files.close(fd);
                throw new Refused(FileSystem.Why.IS_A_DIRECTORY);
            }
            setDescriptor(t, (Obj) a[0], fd);
            return null;
        });

        stream(reg, out + "write(IZ)V", (t, a) -> {
            write(t, (Obj) a[0], new byte[] {(byte) (int) (Integer) a[1]});
            return null;
        });
        stream(reg, out + "writeBytes([BIIZ)V", (t, a) -> {
            write(t, (Obj) a[0], bytes(t, (Arr) a[1], (Integer) a[2], (Integer) a[3]));
            return null;
        });
        stream(reg, raf + "write0(I)V", (t, a) -> {
            vm.os.files.write(descriptor(t, (Obj) a[0]), new byte[] {(byte) (int) (Integer) a[1]});
            return null;
        });
        stream(reg, raf + "writeBytes0([BII)V", (t, a) -> {
            vm.os.files.write(descriptor(t, (Obj) a[0]), bytes(t, (Arr) a[1], (Integer) a[2], (Integer) a[3]));
            return null;
        });
        FileOp readOne = (t, a) -> {
            byte[] b = vm.os.files.read(input(t, (Obj) a[0]), 1);
            return b.length == 0 ? -1 : b[0] & 0xff;
        };
        FileOp readSome = (t, a) -> {
            byte[] b = vm.os.files.read(input(t, (Obj) a[0]), (Integer) a[3]);
            store(t, (Arr) a[1], (Integer) a[2], b);
            return b.length == 0 && (Integer) a[3] > 0 ? -1 : b.length;
        };
        stream(reg, in + "read0()I", readOne);
        stream(reg, in + "readBytes([BII)I", readSome);
        stream(reg, raf + "read0()I", readOne);
        stream(reg, raf + "readBytes0([BII)I", readSome);
        FileOp size = (t, a) -> vm.os.files.size(descriptor(t, (Obj) a[0]));
        FileOp position = (t, a) -> vm.os.files.position(descriptor(t, (Obj) a[0]));
        stream(reg, in + "length0()J", size);
        stream(reg, in + "position0()J", position);
        stream(reg, in + "skip0(J)J", (t, a) -> {
            int fd = descriptor(t, (Obj) a[0]);
            vm.os.files.seek(fd, vm.os.files.position(fd) + (Long) a[1]);
            return a[1];
        });
        stream(reg, in + "available0()I", (t, a) -> {
            int fd = descriptor(t, (Obj) a[0]);
            return (int) Math.max(0, vm.os.files.size(fd) - vm.os.files.position(fd));
        });
        file(reg, in + "isRegularFile0(Ljava/io/FileDescriptor;)Z", io, (t, a) -> descriptor(fd(t, a[1])), (t, a) -> vm.os.files.isDirectory(fd(t, a[1])) ? 0 : 1);
        stream(reg, raf + "length0()J", size);
        stream(reg, raf + "getFilePointer()J", position);
        stream(reg, raf + "seek0(J)V", (t, a) -> {
            vm.os.files.seek(descriptor(t, (Obj) a[0]), (Long) a[1]);
            return null;
        });
        stream(reg, raf + "setLength0(J)V", (t, a) -> {
            int fd = descriptor(t, (Obj) a[0]);
            vm.os.files.setSize(fd, (Long) a[1]);
            if (vm.os.files.position(fd) > (Long) a[1]) {
                vm.os.files.seek(fd, (Long) a[1]); // the JDK's native does, where the system leaves the position past the end
            }
            return null;
        });
        // A sync may store names too, on some file systems: so it touches them.
        file(reg, "java/io/FileDescriptor.sync0()V", "java/io/SyncFailedException", (t, a) -> descriptor(fd(t, a[0])).and(FILES, NAMES, true), (t, a) -> {
            if (fd(t, a[0]) == -1) {
                vm.throwNew(t, "java/io/SyncFailedException", "sync failed");
                return null;
            }
            vm.os.files.sync(fd(t, a[0]), vm.os.descriptorSync());
            return null;
        });
        // A close may be what lets a name go (Windows): so it touches the names.
        file(reg, "java/io/FileDescriptor.close0()V", io, (t, a) -> descriptor(fd(t, a[0])).and(FILES, NAMES, true), (t, a) -> {
            vm.os.files.close(fd(t, a[0]));
            setFd(t, a[0], -1);
            return null;
        });
        file(reg, "java/io/FileCleanable.cleanupClose0(IJ)V", io, (t, a) -> descriptor((Integer) a[0]).and(FILES, NAMES, true), (t, a) -> {
            vm.os.files.close((Integer) a[0]);
            return null;
        });

        // The attribute bits are java.io.FileSystem's own: exists 1, regular 2, directory 4.
        asked(reg, fs + "getBooleanAttributes0(Ljava/io/File;)I", false, (t, a) -> {
            FileSystem.Facts f = vm.os.files.facts(path(t, a[1]));
            return f == null ? 0 : f.directory() ? 5 : 3;
        });
        // Permissions are not modelled: what is there can be read and written, and a directory entered (1 asks for that).
        asked(reg, fs + "checkAccess0(Ljava/io/File;I)Z", false, (t, a) -> {
            FileSystem.Facts f = vm.os.files.facts(path(t, a[1]));
            return f != null && ((Integer) a[2] != 1 || f.directory()) ? 1 : 0;
        });
        asked(reg, fs + "getLength0(Ljava/io/File;)J", false, (t, a) -> {
            FileSystem.Facts f = vm.os.files.facts(path(t, a[1]));
            return f == null ? 0L : f.size();
        });
        asked(reg, fs + "getLastModifiedTime0(Ljava/io/File;)J", false, (t, a) -> {
            FileSystem.Facts f = vm.os.files.facts(path(t, a[1]));
            return f == null ? 0L : f.modifiedMillis();
        });
        asked(reg, fs + "setLastModifiedTime0(Ljava/io/File;J)Z", true, (t, a) -> {
            vm.os.files.setModified(path(t, a[1]), (Long) a[2]);
            return 1;
        });
        asked(reg, fs + "delete0(Ljava/io/File;)Z", true, (t, a) -> {
            vm.os.files.remove(path(t, a[1]));
            return 1;
        });
        asked(reg, fs + "createDirectory0(Ljava/io/File;)Z", true, (t, a) -> {
            vm.os.files.makeDirectory(path(t, a[1]));
            return 1;
        });
        reg.accept(fs + "rename0(Ljava/io/File;Ljava/io/File;)Z", (t, a) -> {
            String from = path(t, a[1]);
            String to = path(t, a[2]);
            FileSystem.Facts target = vm.os.files.facts(to);
            if (!vm.visible(t, target == null ? names(from) : names(from).and(FILES, (int) target.id(), true))) {
                return Natives.RETRY;
            }
            try {
                vm.os.files.rename(from, to, vm.os.renameReplaces());
                return 1;
            } catch (Refused e) {
                return 0;
            }
        });
        reg.accept(fs + "createFileExclusively0(Ljava/lang/String;)Z", (t, a) -> {
            String path = string(t, a[1]);
            if (!vm.visible(t, names(path))) {
                return Natives.RETRY;
            }
            try {
                vm.os.files.close(vm.os.files.open(path, new How(false, true, true, true, false, false, false, false)));
                return 1;
            } catch (Refused e) {
                if (e.why == FileSystem.Why.EXISTS) {
                    return 0;
                }
                vm.throwNew(t, io, vm.os.says(e.why));
                return null;
            }
        });
        asked(reg, fs + "list0(Ljava/io/File;)[Ljava/lang/String;", false, (t, a) -> strings(t, vm.os.files.list(path(t, a[1]))));
        // The canonical form of a path, as the JDK's native makes it where there are no links: absolute, with "." and
        // ".." taken out by the text. Our reading: on a file system that takes "a" and "A" as one name it is not turned
        // to the name as stored.
        reg.accept(fs + "canonicalize0(Ljava/lang/String;)Ljava/lang/String;", (t, a) -> {
            PathRules paths = vm.os.paths();
            String cwd = vm.os.workingDirectory();
            String path = string(t, a[1]);
            java.util.ArrayList<String> names = new java.util.ArrayList<>();
            for (String name : paths.names(path, cwd)) {
                if (!name.equals("..")) {
                    names.add(name);
                } else if (!names.isEmpty()) {
                    names.remove(names.size() - 1);
                }
            }
            return vm.string(t, cwd.substring(0, paths.prefixLength(cwd)) + String.join(String.valueOf(paths.separator()), names));
        });
        reg.accept(fs + "getNameMax0(Ljava/lang/String;)J", (t, a) -> 255L);
        reg.accept(fs + "getNameMax0(Ljava/lang/String;)I", (t, a) -> 255);
        reg.accept(fs + "setPermission0(Ljava/io/File;IZZ)Z", (t, a) -> {
            throw vm.unmodelled("file permissions (File.setReadable and the like)");
        });
        reg.accept(fs + "setReadOnly0(Ljava/io/File;)Z", (t, a) -> {
            throw vm.unmodelled("file permissions (File.setReadOnly)");
        });
        reg.accept(fs + "getSpace0(Ljava/io/File;I)J", (t, a) -> {
            throw vm.unmodelled("a disk's free space");
        });

        // ---- the system's facts ----
        reg.accept("java/lang/Runtime.availableProcessors()I", (t, a) -> vm.os.processors());
        reg.accept("java/lang/ProcessHandleImpl.getCurrentPid0()J", (t, a) -> vm.os.processId());
        reg.accept("java/lang/ProcessHandleImpl.initNative()V", (t, a) -> null);
        // In place of its body, which reads the whole environment through a native block of bytes and a map class made for it: the one variable, from the run's operating system.
        reg.accept("java/lang/System.getenv(Ljava/lang/String;)Ljava/lang/String;", (t, a) -> {
            String v = vm.os.environment().get(string(t, a[0]));
            return v == null ? null : vm.string(t, v);
        });

        reg.accept("java/lang/ProcessImpl.init()V", (t, a) -> null); // starting a process has other natives, without models
        reg.accept("sun/management/VMManagementImpl.getProcessId()I", (t, a) -> (int) vm.os.processId());
        reg.accept("java/lang/ProcessEnvironment.environ()[[B", (t, a) -> {
            java.util.TreeMap<String, String> all = new java.util.TreeMap<>(vm.os.environment());
            Arr block = vm.newArray(t, vm.klass("[[B"), 2 * all.size());
            int i = 0;
            for (java.util.Map.Entry<String, String> e : all.entrySet()) { // a name and its value in turn
                block.poke(i++, ClassNatives.bytes(vm, t, e.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                block.poke(i++, ClassNatives.bytes(vm, t, e.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            }
            return block;
        });

        // A Windows JDK's form of the same.
        reg.accept("java/lang/ProcessEnvironment.environmentBlock()Ljava/lang/String;", (t, a) -> vm.string(t, environmentBlock(vm.os.environment())));
        if (WINDOWS_JDK) {
            // The classes stepped are the host's JDK's. A Windows JDK's Path knows only paths with a drive, whichever system the run pretends to be on.
            reg.accept("jdk/internal/util/StaticProperty.userDir()Ljava/lang/String;", (t, a) -> vm.intern(windowsDirectory(vm.os.workingDirectory())));
            // Where a Windows JDK's java.nio.file first goes, before any native of its own that would have a name.
            reg.accept("sun/nio/fs/NativeBuffers.getNativeBuffer(I)Lsun/nio/fs/NativeBuffer;", (t, a) -> {
                throw vm.unmodelled(Missing.WINDOWS_FILES);
            });
        }

        // ---- random bytes ----
        // In place of their bodies, which find a provider of random numbers through the security providers' tables
        // (built by reflection) and read the host's entropy: the run's own stream. A draw is a step that touches the stream.
        reg.accept("java/security/SecureRandom.<init>()V", (t, a) -> null);
        reg.accept("java/security/SecureRandom.nextBytes([B)V", (t, a) -> {
            if (!vm.visible(t, Footprint.of(ENTROPY, 0, true))) {
                return Natives.RETRY;
            }
            Arr into = (Arr) a[1];
            store(t, into, 0, vm.os.entropy.bytes(into.length));
            return null;
        });

        reg.accept("java/security/SecureRandom.generateSeed(I)[B", (t, a) -> {
            int n = (Integer) a[1];
            if (n < 0) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", "numBytes cannot be negative");
                return Natives.CALLED;
            }
            if (!vm.visible(t, Footprint.of(ENTROPY, 0, true))) {
                return Natives.RETRY;
            }
            return ClassNatives.bytes(vm, t, vm.os.entropy.bytes(n));
        });
        reg.accept("java/security/SecureRandom.setSeed([B)V", (t, a) -> null); // it adds to what is random already
        reg.accept("java/security/SecureRandom.getAlgorithm()Ljava/lang/String;", (t, a) -> {
            Object given = vm.getField((Obj) a[0], "algorithm"); // null for one made by new SecureRandom()
            return given != null ? given : vm.intern(vm.platform.os() == nz.rd.determino.interp.Platform.Os.WINDOWS ? "DRBG" : "NativePRNG");
        });

        // The JDK's own image of its modules, which is no file of this system.
        reg.accept("jdk/internal/jrtfs/SystemImage.open()Ljdk/internal/jrtfs/SystemImage;", (t, a) -> {
            throw vm.unmodelled("the JDK's own classes as files (jrt:/)");
        });
        reg.accept("jdk/internal/module/SystemModuleFinders.ofSystem()Ljava/lang/module/ModuleFinder;", (t, a) -> {
            throw vm.unmodelled("ModuleFinder.ofSystem");
        });

        // ---- the referee's services ----
        reg.accept("nz/rd/determino/guest/Power.mayFail()Z", (t, a) -> {
            if (!vm.visible(t, Footprint.ALL)) {
                return Natives.RETRY;
            }
            int choice = vm.chooser.choose("crash", 1 + vm.os.files.crashChoices());
            if (choice == 0) {
                return 0;
            }
            vm.os.files.crash(choice - 1);
            return 1;
        });
        reg.accept("nz/rd/determino/guest/Outside.tell(Ljava/lang/String;)V", (t, a) -> {
            if (!vm.visible(t, Footprint.ALL)) {
                return Natives.RETRY;
            }
            vm.os.told.add(vm.hostString(a[0]));
            return null;
        });
        reg.accept("nz/rd/determino/guest/Outside.told()I", (t, a) -> vm.os.told.size());
        reg.accept("nz/rd/determino/guest/WallClock.mayJump(J)J", (t, a) -> {
            if (!vm.visible(t, Footprint.ALL)) {
                return Natives.RETRY;
            }
            long by = new long[] {0, (Long) a[0], -(Long) a[0]}[vm.chooser.choose("wall-clock", 3)];
            vm.os.clock.setWallBy(by);
            return by;
        });
    }

    private static final long ENTROPY = -0x454e5452L;

    /**
     * For a run on a system whose paths are not those of the JDK stepped. In place of the bodies of java.io.File's path
     * methods: the system's own rules. In place of java.nio.file's way in: the end of the run, by name.
     */
    static void registerForSystem(Machine vm, BiConsumer<String, Natives.Model> reg) {
        if (!vm.os.pathsAreTheSteppedJdks()) {
            reg.accept("java/nio/file/FileSystems.getDefault()Ljava/nio/file/FileSystem;", (t, a) -> {
                throw vm.unmodelled("java.nio.file on " + vm.os.name() + " (its path and file system classes are not in the JDK image the referee runs on)");
            });
        }
        if (!vm.os.pathsAreTheSteppedJdks() || WINDOWS_JDK) {
            new OsNatives(vm).systemsPaths(reg);
        }
    }

    private void systemsPaths(BiConsumer<String, Natives.Model> reg) {
        String fs = JAVA_IO;
        PathRules paths = vm.os.paths();
        reg.accept(fs + "normalize(Ljava/lang/String;)Ljava/lang/String;", (t, a) -> vm.string(t, paths.normalize(string(t, a[1]))));
        reg.accept(fs + "prefixLength(Ljava/lang/String;)I", (t, a) -> paths.prefixLength(string(t, a[1])));
        reg.accept(fs + "resolve(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", (t, a) -> vm.string(t, paths.resolve(string(t, a[1]), string(t, a[2]))));
        reg.accept(fs + "getDefaultParent()Ljava/lang/String;", (t, a) -> {
            throw vm.unmodelled("a path from the current drive's root (a File made with an empty parent) on " + vm.os.name());
        });
        if (WINDOWS_JDK && vm.os.pathsAreTheSteppedJdks()) { // a run on Linux or a Mac, with a Windows JDK's classes
            reg.accept(fs + "isAbsolute(Ljava/io/File;)Z", (t, a) -> paths.isAbsolute(path(t, a[1])) ? 1 : 0);
            reg.accept(fs + "isInvalid(Ljava/io/File;)Z", (t, a) -> path(t, a[1]).indexOf('\0') >= 0 ? 1 : 0);
            reg.accept(fs + "resolve(Ljava/io/File;)Ljava/lang/String;", (t, a) -> {
                String path = path(t, a[1]);
                return vm.string(t, paths.isAbsolute(path) ? path : paths.resolve(vm.os.workingDirectory(), path));
            });
            reg.accept(fs + "getDefaultParent()Ljava/lang/String;", (t, a) -> vm.intern("/"));
            // Before its body: the file of a "file:" URL, which that JDK's handler has just made with "\\" for each "/".
            String handler = "sun/net/www/protocol/file/Handler", made = "createFileURLConnection(Ljava/net/URL;Ljava/io/File;)Ljava/net/URLConnection;";
            reg.accept(handler + "." + made, (t, a) -> {
                String path = paths.normalize(path(t, a[2]).replace('\\', '/'));
                vm.setField((Obj) a[2], "path", vm.string(t, path));
                vm.setField((Obj) a[2], "prefixLength", paths.prefixLength(path));
                vm.invoke.push(t, vm.klass(handler).methods.get(made), a, null);
                return Natives.CALLED;
            });
            reg.accept(fs + "fromURIPath(Ljava/lang/String;)Ljava/lang/String;", (t, a) -> vm.string(t, paths.normalize(string(t, a[1]))));
        }
        reg.accept(fs + "compare(Ljava/io/File;Ljava/io/File;)I", (t, a) -> paths.compare(path(t, a[1]), path(t, a[2])));
        // As File.hashCode's own text says: of the path, on Windows in lower case, xor 1234321.
        reg.accept(fs + "hashCode(Ljava/io/File;)I", (t, a) -> {
            String path = path(t, a[1]);
            return (vm.os.pathsAreTheSteppedJdks() ? path : path.toLowerCase(java.util.Locale.ENGLISH)).hashCode() ^ 1234321;
        });
    }

    /** The checksums of java.util.zip, over bytes as the thread sees them. (Compression is not modelled.) */
    private void checksums(BiConsumer<String, Natives.Model> reg) {
        reg.accept("java/util/zip/CRC32.update(II)I", (t, a) -> crc((Integer) a[0], new byte[] {(byte) (int) (Integer) a[1]}));
        reg.accept("java/util/zip/CRC32.updateBytes0(I[BII)I", (t, a) -> crc((Integer) a[0], bytes(t, (Arr) a[1], (Integer) a[2], (Integer) a[3])));
        reg.accept("java/util/zip/Adler32.update(II)I", (t, a) -> adler((Integer) a[0], new byte[] {(byte) (int) (Integer) a[1]}));
        reg.accept("java/util/zip/Adler32.updateBytes(I[BII)I", (t, a) -> adler((Integer) a[0], bytes(t, (Arr) a[1], (Integer) a[2], (Integer) a[3])));
    }

    /** The polynomial of ISO 3309, as RFC 1952 has it, least significant bit first. */
    private static int crc(int crc, byte[] bytes) {
        int c = ~crc;
        for (byte b : bytes) {
            c ^= b & 0xff;
            for (int i = 0; i < 8; i++) {
                c = c >>> 1 ^ ((c & 1) != 0 ? 0xEDB88320 : 0);
            }
        }
        return ~c;
    }

    /** RFC 1950's two sums modulo 65521. */
    private static int adler(int adler, byte[] bytes) {
        int one = adler & 0xffff;
        int two = adler >>> 16;
        for (byte b : bytes) {
            one = (one + (b & 0xff)) % 65521;
            two = (two + one) % 65521;
        }
        return two << 16 | one;
    }

    // ---- reading and writing the program's objects, as its thread sees them ----

    Object field(GuestThread t, Obj o, String name) {
        return vm.access.read(t.id, new Loc(o, o.klass.field(name).slot), 0, Mode.PLAIN);
    }

    void setField(GuestThread t, Obj o, String name, Object value) {
        vm.access.write(t.id, new Loc(o, o.klass.field(name).slot), value, 0, 0, Mode.PLAIN);
    }

    /** A FileDescriptor's number. */
    int fd(GuestThread t, Object descriptor) {
        return (Integer) field(t, (Obj) descriptor, "fd");
    }

    void setFd(GuestThread t, Object descriptor, int fd) {
        setField(t, (Obj) descriptor, "fd", fd);
    }

    /** The descriptor number of a stream (or RandomAccessFile). */
    private int descriptor(GuestThread t, Obj stream) {
        return fd(t, field(t, stream, "fd"));
    }

    /** What a FileOutputStream writes: to a file, or to the program's output by FileDescriptor.out or err. */
    private void write(GuestThread t, Obj stream, byte[] bytes) throws Refused {
        int fd = descriptor(t, stream);
        if (fd == 1 || fd == 2) {
            vm.stdout.append(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        } else {
            vm.os.files.write(fd, bytes);
        }
    }

    private int input(GuestThread t, Obj stream) {
        int fd = descriptor(t, stream);
        if (fd == 0) {
            throw vm.unmodelled("reading input by FileDescriptor.in (System.in is there, and has nothing in it)");
        }
        return fd;
    }

    private void setDescriptor(GuestThread t, Obj stream, int fd) {
        setFd(t, field(t, stream, "fd"), fd);
    }

    private String path(GuestThread t, Object file) {
        return string(t, field(t, (Obj) file, "path"));
    }

    byte[] bytes(GuestThread t, Arr from, int offset, int count) {
        byte[] b = new byte[count];
        for (int i = 0; i < count; i++) {
            b[i] = (byte) at(t, from, offset + i);
        }
        return b;
    }

    void store(GuestThread t, Arr into, int offset, byte[] b) {
        for (int i = 0; i < b.length; i++) {
            vm.access.write(t.id, new Loc(into, offset + i), (int) b[i], 0, 0, Mode.PLAIN);
        }
    }

    Arr strings(GuestThread t, List<String> strings) {
        Arr array = vm.newArray(t, vm.arrayOf(vm.klass("java/lang/String")), strings.size());
        for (int i = 0; i < strings.size(); i++) {
            vm.access.write(t.id, new Loc(array, i), vm.string(t, strings.get(i)), 0, 0, Mode.PLAIN);
        }
        return array;
    }

    /** A String of the program's, as its thread sees it. */
    String string(GuestThread t, Object s) {
        Arr value = (Arr) field(t, (Obj) s, "value");
        boolean latin1 = (Integer) field(t, (Obj) s, "coder") == 0;
        char[] c = new char[latin1 ? value.length : value.length / 2];
        for (int i = 0; i < c.length; i++) {
            if (latin1) {
                c[i] = (char) (at(t, value, i) & 0xff);
            } else {
                c[i] = (char) (at(t, value, 2 * i) & 0xff | (at(t, value, 2 * i + 1) & 0xff) << 8);
            }
        }
        return new String(c);
    }

    private int at(GuestThread t, Arr a, int i) {
        return (Integer) vm.access.read(t.id, new Loc(a, i), 0, Mode.PLAIN);
    }
}
