package nz.rd.determino.interp.vm;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import nz.rd.determino.interp.os.FileSystem;
import nz.rd.determino.interp.os.FileSystem.How;
import nz.rd.determino.interp.os.FileSystem.Refused;
import nz.rd.determino.interp.os.FileSystem.Why;
import nz.rd.determino.interp.sched.Sleep.Footprint;

/**
 * The boundary to the operating system for java.nio: FileChannel (sun.nio.ch) and java.nio.file's paths and Files
 * (sun.nio.fs). As in {@link OsNatives}, the JDK's classes above run as they are and what an operation does is the
 * {@code os} package's to say. So what Files.move does without ATOMIC_MOVE (delete the target, then rename: files.md
 * M6) is not modelled here: it is the JDK's own code, stepped.
 *
 * <p>The classes stepped are the Linux ones of the JDK image the referee runs on, so the numbers that pass here
 * (open flags, mode bits, error numbers) are that image's constants whichever system the run pretends; the system's
 * own words for an error come from {@code os}. On a system whose paths are not Unix's (Windows) java.nio.file ends
 * the run by name; a FileChannel got from a java.io stream works there too.
 *
 * <p>Bodies replaced by models: the JDK passes paths and channel data to its natives through memory outside the
 * heap, which this machine does not have. So in place of sun.nio.fs.UnixNativeDispatcher's methods that take a path
 * (open, stat, stat2, lstat, access, mkdir, rmdir, unlink, rename, opendir, realpath) and of sun.nio.ch.IOUtil's read
 * and write of one buffer, the same calls are made on the model straight from the path's bytes and the buffer's
 * array.
 *
 * <p>Not here: buffers outside the heap (direct buffers), reads and writes of several buffers at once, file locks
 * (files.md R9, R10, M8), mapped files (R11, D4, M3), transfers between channels, links, owners and permissions (a
 * file's mode is taken and ignored), file stores, watching a directory.
 */
final class NioFileNatives {
    private final Machine vm;
    private final OsNatives os;

    private final AgreedNumbers numbers;

    private NioFileNatives(Machine vm, OsNatives os) {
        this.vm = vm;
        this.os = os;
        numbers = new AgreedNumbers();
    }

    static void register(Machine vm, OsNatives os, BiConsumer<String, Natives.Model> reg) {
        new NioFileNatives(vm, os).register(reg);
    }

    /** The error number the stepped classes know a refusal by; those they have no name for are the same on Linux and a Mac. */
    private int errno(Why why) {
        return switch (why) {
            case NO_SUCH_FILE -> numbers.file("ENOENT");
            case IO_ERROR, AFTER_CRASH -> 5;
            case BAD_DESCRIPTOR -> 9;
            case DENIED -> numbers.file("EACCES");
            case IN_USE -> 16;
            case EXISTS -> numbers.file("EEXIST");
            case NOT_A_DIRECTORY -> numbers.file("ENOTDIR");
            case IS_A_DIRECTORY -> numbers.file("EISDIR");
            case INVALID -> numbers.file("EINVAL");
            case NO_SPACE -> numbers.file("ENOSPC");
            case NOT_EMPTY -> numbers.file("ENOTEMPTY");
        };
    }

    /** Throws sun.nio.fs.UnixException with the error number, as the JDK's natives do; the classes above turn it into the exception the program sees. */
    private Object refuse(GuestThread t, Refused e) {
        Klass k = vm.klass("sun/nio/fs/UnixException");
        Obj x = vm.newObject(t, k);
        Frame f = new Frame(k.methods.get("<init>(I)V"), vm.mem);
        f.locals[0] = x;
        f.locals[1] = errno(e.why);
        f.onReturn = v -> t.pendingThrow = x;
        f.onReturnHolds = x;
        vm.push(t, f);
        vm.initNow(t, k);
        return null;
    }

    /** A UnixPath as the system would be given it. */
    private String path(GuestThread t, Object unixPath) {
        Arr bytes = (Arr) os.field(t, (Obj) unixPath, "path");
        String s = new String(os.bytes(t, bytes, 0, bytes.length), StandardCharsets.UTF_8);
        return s.isEmpty() ? "." : s;
    }

    /** Registers an operation on a path that throws UnixException when refused. */
    private void onPath(BiConsumer<String, Natives.Model> reg, String key, boolean changes, OsNatives.FileOp op) {
        reg.accept("sun/nio/fs/UnixNativeDispatcher." + key, (t, a) -> {
            String path = path(t, a[0]);
            if (!vm.visible(t, changes ? os.names(path) : os.looks(path))) {
                return Natives.RETRY;
            }
            try {
                return op.run(t, a);
            } catch (Refused e) {
                return refuse(t, e);
            }
        });
    }

    /** The same for one on an open file. */
    private void onOpen(BiConsumer<String, Natives.Model> reg, String key, OsNatives.FileOp op) {
        reg.accept("sun/nio/fs/UnixNativeDispatcher." + key, (t, a) -> {
            if (!vm.visible(t, os.descriptor((Integer) a[0]))) {
                return Natives.RETRY;
            }
            try {
                return op.run(t, a);
            } catch (Refused e) {
                return refuse(t, e);
            }
        });
    }

    private void attributes(GuestThread t, Object into, FileSystem.Facts f) {
        Obj a = (Obj) into;
        // The mode: the kind of file (a directory 040000, a regular file 0100000) and, permissions not being modelled, the usual ones.
        os.setField(t, a, "st_mode", f.directory() ? 0040755 : 0100644);
        os.setField(t, a, "st_ino", f.id());
        os.setField(t, a, "st_dev", 1L);
        os.setField(t, a, "st_nlink", 1);
        os.setField(t, a, "st_size", f.size());
        for (String time : new String[] {"st_atime", "st_mtime", "st_ctime"}) {
            os.setField(t, a, time + "_sec", Math.floorDiv(f.modifiedMillis(), 1000));
            os.setField(t, a, time + "_nsec", Math.floorMod(f.modifiedMillis(), 1000) * 1_000_000L);
        }
    }

    private boolean has(int flags, String flag) {
        return (flags & numbers.file(flag)) != 0;
    }

    private void register(BiConsumer<String, Natives.Model> reg) {
        String io = "java/io/IOException";
        String d = "sun/nio/fs/UnixNativeDispatcher.";
        // What the system can do beyond the plain calls (openat, futimens, extended attributes, birth times): nothing, so the JDK takes its plain paths.
        reg.accept(d + "init()I", (t, a) -> 0);
        reg.accept(d + "getcwd()[B", (t, a) -> guestBytes(t, vm.os.workingDirectory()));
        reg.accept(d + "strerror(I)[B", (t, a) -> {
            for (Why why : Why.values()) {
                if (errno(why) == (Integer) a[0]) {
                    return guestBytes(t, vm.os.says(why));
                }
            }
            return guestBytes(t, "error " + a[0]);
        });

        // The flags: 0, 1, 2 for read, write, both, and the rest by their names.
        // NIO opens with leave for others to delete (files.md M12): the last flag.
        onPath(reg, "open(Lsun/nio/fs/UnixPath;II)I", true, (t, a) -> {
            int flags = (Integer) a[1];
            int access = flags & 3;
            return vm.os.files.open(path(t, a[0]), new How(access != 1, access != 0, has(flags, "O_CREAT"), has(flags, "O_EXCL"), has(flags, "O_TRUNC"), has(flags, "O_APPEND"), has(flags, "O_SYNC") || has(flags, "O_DSYNC"), true));
        });
        os.file(reg, d + "close0(I)V", io, (t, a) -> os.descriptor((Integer) a[0]).and(OsNatives.FILES, OsNatives.NAMES, true), (t, a) -> {
            vm.os.files.close((Integer) a[0]);
            return null;
        });
        OsNatives.FileOp stat = (t, a) -> {
            attributes(t, a[1], vm.os.files.existingFacts(path(t, a[0])));
            return null;
        };
        onPath(reg, "stat(Lsun/nio/fs/UnixPath;Lsun/nio/fs/UnixFileAttributes;)V", false, stat);
        onPath(reg, "lstat(Lsun/nio/fs/UnixPath;Lsun/nio/fs/UnixFileAttributes;)V", false, stat);
        // These two answer with the error number, 0 for none, and throw nothing.
        reg.accept(d + "stat2(Lsun/nio/fs/UnixPath;Lsun/nio/fs/UnixFileAttributes;)I", (t, a) -> {
            String path = path(t, a[0]);
            if (!vm.visible(t, os.looks(path))) {
                return Natives.RETRY;
            }
            try {
                attributes(t, a[1], vm.os.files.existingFacts(path));
                return 0;
            } catch (Refused e) {
                return errno(e.why);
            }
        });
        reg.accept(d + "access(Lsun/nio/fs/UnixPath;I)I", (t, a) -> {
            String path = path(t, a[0]);
            if (!vm.visible(t, os.looks(path))) {
                return Natives.RETRY;
            }
            try {
                boolean directory = vm.os.files.existingFacts(path).directory();
                return ((Integer) a[1] & 1) != 0 && !directory ? errno(Why.DENIED) : 0; // no file here is a program
            } catch (Refused e) {
                return errno(e.why);
            }
        });
        reg.accept(d + "fstat0(ILsun/nio/fs/UnixFileAttributes;)V", (t, a) -> {
            try {
                if (!vm.visible(t, os.descriptor((Integer) a[0]))) {
                    return Natives.RETRY;
                }
                attributes(t, a[1], vm.os.files.facts((int) (Integer) a[0]));
                return null;
            } catch (Refused e) {
                return refuse(t, e);
            }
        });
        // Times are microseconds: of the last access, which isn't kept, and of the last change.
        onPath(reg, "utimes(Lsun/nio/fs/UnixPath;JJ)V", true, (t, a) -> {
            vm.os.files.setModified(path(t, a[0]), Math.floorDiv((Long) a[2], 1000));
            return null;
        });
        onOpen(reg, "futimes0(IJJ)V", (t, a) -> {
            vm.os.files.setModified((int) (Integer) a[0], Math.floorDiv((Long) a[2], 1000));
            return null;
        });
        // The same in nanoseconds: a Mac's JDK asks so, and a later JDK's on Linux (seen in 25).
        onOpen(reg, "futimens0(IJJ)V", (t, a) -> {
            vm.os.files.setModified((int) (Integer) a[0], Math.floorDiv((Long) a[2], 1_000_000));
            return null;
        });
        reg.accept("sun/nio/fs/BsdNativeDispatcher.initIDs()V", (t, a) -> null);
        // In place of its body, which has a Mac's file system share the blocks of the two files: IOStatus.UNSUPPORTED_CASE, as where that system can't. The JDK then copies.
        reg.accept("sun/nio/fs/BsdFileSystem.clone(Lsun/nio/fs/UnixPath;Lsun/nio/fs/UnixPath;Z)I", (t, a) -> -6);
        // Whose a file is and who may do what with it aren't modelled: a copy asks for both to be as the original's.
        onOpen(reg, "fchown0(III)V", (t, a) -> null);
        onOpen(reg, "fchmod0(II)V", (t, a) -> null);
        String linux = "sun/nio/fs/LinuxNativeDispatcher.";
        reg.accept(linux + "init()V", (t, a) -> null);
        for (String system : new String[] {"Linux", "Bsd"}) {
            reg.accept("sun/nio/fs/" + system + "FileSystem.copyNonPosixAttributes(II)V", (t, a) -> null); // files have no attributes of the program's own
        }
        reg.accept("sun/nio/fs/UnixFileSystem.temporaryBufferSize(Lsun/nio/fs/UnixPath;Lsun/nio/fs/UnixPath;)I", (t, a) -> 8192); // asks the file system for its blocks' size; the buffer isn't used
        // The JDK's copy of a file gets itself a buffer outside the heap, for systems without a direct copy: here one with
        // no memory behind it, so that whoever does use it comes to an access that isn't modelled.
        reg.accept("sun/nio/ch/Util.getTemporaryDirectBuffer(I)Ljava/nio/ByteBuffer;", (t, a) -> {
            Klass k = vm.klass("java/nio/DirectByteBuffer");
            if (!vm.ensureInit(t, k)) {
                return Natives.RETRY;
            }
            Obj buffer = vm.newObject(t, k);
            vm.invoke.push(t, k.methods.get("<init>(JJ)V"), new Object[] {buffer, 4096L, (long) (Integer) a[0]}, v -> t.frames.getLast().push(buffer));
            return Natives.CALLED;
        });
        reg.accept(linux + "posix_fadvise(IJJI)I", (t, a) -> 0);
        // The copy of a file is one step of the run; in a JVM it is several calls of the system.
        Natives.Model copy = (t, a) -> {
            if (!vm.visible(t, os.descriptor((Integer) a[0]).and(OsNatives.FILES, (int) vm.os.files.fileOf((Integer) a[1]), false))) {
                return Natives.RETRY;
            }
            try {
                vm.os.files.write((Integer) a[0], vm.os.files.read((Integer) a[1], Integer.MAX_VALUE));
                return 0;
            } catch (Refused e) {
                return refuse(t, e);
            }
        };
        reg.accept(linux + "directCopy0(IIJ)I", copy);
        reg.accept("sun/nio/fs/BsdFileSystem.directCopy0(IIJ)I", copy);
        reg.accept("sun/nio/fs/UnixFileSystem.bufferedCopy0(IIJIJ)V", copy);
        onPath(reg, "mkdir(Lsun/nio/fs/UnixPath;I)V", true, (t, a) -> {
            vm.os.files.makeDirectory(path(t, a[0]));
            return null;
        });
        // unlink is for files and rmdir for directories: each refuses the other's.
        onPath(reg, "unlink(Lsun/nio/fs/UnixPath;)V", true, (t, a) -> {
            FileSystem.Facts f = vm.os.files.facts(path(t, a[0]));
            if (f != null && f.directory()) {
                throw new Refused(Why.IS_A_DIRECTORY);
            }
            vm.os.files.remove(path(t, a[0]));
            return null;
        });
        onPath(reg, "rmdir(Lsun/nio/fs/UnixPath;)V", true, (t, a) -> {
            FileSystem.Facts f = vm.os.files.facts(path(t, a[0]));
            if (f != null && !f.directory()) {
                throw new Refused(Why.NOT_A_DIRECTORY);
            }
            vm.os.files.remove(path(t, a[0]));
            return null;
        });
        // The system's rename, which replaces (files.md R5, M5).
        reg.accept(d + "rename(Lsun/nio/fs/UnixPath;Lsun/nio/fs/UnixPath;)V", (t, a) -> {
            String from = path(t, a[0]);
            String to = path(t, a[1]);
            FileSystem.Facts target = vm.os.files.facts(to);
            if (!vm.visible(t, target == null ? os.names(from) : os.names(from).and(OsNatives.FILES, (int) target.id(), true))) {
                return Natives.RETRY;
            }
            try {
                vm.os.files.rename(from, to, true);
                return null;
            } catch (Refused e) {
                return refuse(t, e);
            }
        });
        onPath(reg, "opendir(Lsun/nio/fs/UnixPath;)J", false, (t, a) -> vm.os.files.openListing(path(t, a[0])));
        reg.accept(d + "readdir0(J)[B", (t, a) -> {
            if (!vm.visible(t, Footprint.of(OsNatives.FILES, OsNatives.NAMES, false))) {
                return Natives.RETRY;
            }
            String name = vm.os.files.nextListed((Long) a[0]);
            return name == null ? null : guestBytes(t, name);
        });
        reg.accept(d + "closedir(J)V", (t, a) -> {
            vm.os.files.closeListing((Long) a[0]);
            return null;
        });
        onPath(reg, "realpath(Lsun/nio/fs/UnixPath;)[B", false, (t, a) -> {
            // There are no links: what is left out are the "." and "..", once every name has been found.
            String path = path(t, a[0]);
            vm.os.files.existingFacts(path);
            java.util.ArrayDeque<String> names = new java.util.ArrayDeque<>();
            for (String name : vm.os.paths().names(path, vm.os.workingDirectory())) {
                if (name.equals("..")) {
                    names.pollLast();
                } else {
                    names.add(name);
                }
            }
            return guestBytes(t, "/" + String.join("/", names));
        });

        // ---- channels ----
        String fd = "sun/nio/ch/UnixFileDispatcherImpl.";
        OsNatives.Touches ofDescriptor = (t, a) -> os.descriptor(os.fd(t, a[0]));
        os.file(reg, fd + "size0(Ljava/io/FileDescriptor;)J", io, ofDescriptor, (t, a) -> vm.os.files.size(os.fd(t, a[0])));
        // Neither a file, a directory nor a link (a device, a pipe): there are none here. A later JDK's channels ask (seen in 25).
        os.file(reg, fd + "isOther0(Ljava/io/FileDescriptor;)Z", io, ofDescriptor, (t, a) -> 0);
        // What is left to read of a file (a later JDK's channels ask; seen in 25).
        os.file(reg, fd + "available0(Ljava/io/FileDescriptor;)I", io, ofDescriptor,
                (t, a) -> (int) Math.max(0, Math.min(Integer.MAX_VALUE, vm.os.files.size(os.fd(t, a[0])) - vm.os.files.position(os.fd(t, a[0])))));
        // With a position it moves there; with -1 it only says where it is.
        os.file(reg, fd + "seek0(Ljava/io/FileDescriptor;J)J", io, ofDescriptor, (t, a) -> {
            if ((Long) a[1] >= 0) {
                vm.os.files.seek(os.fd(t, a[0]), (Long) a[1]);
            }
            return vm.os.files.position(os.fd(t, a[0]));
        });
        os.file(reg, fd + "truncate0(Ljava/io/FileDescriptor;J)I", io, ofDescriptor, (t, a) -> {
            vm.os.files.setSize(os.fd(t, a[0]), (Long) a[1]);
            return 0;
        });
        // Which of the system's calls a force is, is the system's to say (files.md M1). It may store names: so it touches them.
        for (String dispatcher : new String[] {fd, "sun/nio/ch/FileDispatcherImpl."}) { // a Mac's JDK has one of its own, below the common one
            os.file(reg, dispatcher + "force0(Ljava/io/FileDescriptor;Z)I", io, (t, a) -> os.descriptor(os.fd(t, a[0])).and(OsNatives.FILES, OsNatives.NAMES, true), (t, a) -> {
                vm.os.files.sync(os.fd(t, a[0]), vm.os.channelForce((Integer) a[1] != 0));
                return 0;
            });
        }
        os.file(reg, fd + "closeIntFD(I)V", io, (t, a) -> os.descriptor((Integer) a[0]).and(OsNatives.FILES, OsNatives.NAMES, true), (t, a) -> {
            vm.os.files.close((Integer) a[0]);
            return null;
        });
        reg.accept(fd + "allocationGranularity0()J", (t, a) -> 4096L);
        reg.accept("sun/nio/ch/IOUtil.iovMax()I", (t, a) -> 16);
        reg.accept("sun/nio/ch/IOUtil.writevMax()J", (t, a) -> (long) Integer.MAX_VALUE);
        reg.accept("sun/nio/ch/IOUtil.initIDs()V", (t, a) -> null);
        reg.accept("sun/nio/ch/FileChannelImpl.initIDs()V", (t, a) -> null);

        // In place of their bodies, which copy through a buffer outside the heap: the same read or write, between the
        // model and the caller's buffer's array. The position argument is -1 for "at the channel's own position".
        String buffered = "(Ljava/io/FileDescriptor;Ljava/nio/ByteBuffer;JZZILsun/nio/ch/NativeDispatcher;)I";
        // A channel may be a file's or a socket's: a socket's goes to the network's boundary.
        NetNatives net = NetNatives.of(vm);
        several(reg, net, true);
        several(reg, net, false);
        reg.accept("sun/nio/ch/IOUtil.read" + buffered, (t, a) -> {
            int descriptor = os.fd(t, a[0]);
            Obj buffer = (Obj) a[1];
            if (os.field(t, buffer, "isReadOnly").equals(1)) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", "Read-only buffer");
                return null;
            }
            int position = (Integer) os.field(t, buffer, "position");
            int room = (Integer) os.field(t, buffer, "limit") - position;
            int offset = (Integer) os.field(t, buffer, "offset") + position;
            Object count;
            if (!vm.os.files.has(descriptor)) {
                count = room == 0 ? 0 : net.read(t, descriptor, array(t, buffer), offset, room);
            } else {
                if (!vm.visible(t, os.descriptor(descriptor))) {
                    return Natives.RETRY;
                }
                try {
                    long at = (Long) a[2];
                    byte[] b = at < 0 ? vm.os.files.read(descriptor, room) : vm.os.files.readAt(descriptor, at, room);
                    os.store(t, array(t, buffer), offset, b);
                    count = b.length == 0 && room > 0 ? -1 : b.length;
                } catch (Refused e) {
                    vm.throwNew(t, io, vm.os.says(e.why));
                    return null;
                }
            }
            if (count instanceof Integer n && n > 0) {
                os.setField(t, buffer, "position", position + n);
            }
            return count;
        });
        reg.accept("sun/nio/ch/IOUtil.write" + buffered, (t, a) -> {
            int descriptor = os.fd(t, a[0]);
            Obj buffer = (Obj) a[1];
            int position = (Integer) os.field(t, buffer, "position");
            int length = (Integer) os.field(t, buffer, "limit") - position;
            int offset = (Integer) os.field(t, buffer, "offset") + position;
            Object count;
            if (!vm.os.files.has(descriptor)) {
                count = length == 0 ? 0 : net.write(t, descriptor, array(t, buffer), offset, length);
            } else {
                if (!vm.visible(t, os.descriptor(descriptor))) {
                    return Natives.RETRY;
                }
                try {
                    byte[] b = os.bytes(t, array(t, buffer), offset, length);
                    long at = (Long) a[2];
                    if (at < 0) {
                        vm.os.files.write(descriptor, b);
                    } else {
                        vm.os.files.writeAt(descriptor, at, b);
                    }
                    count = length;
                } catch (Refused e) {
                    vm.throwNew(t, io, vm.os.says(e.why));
                    return null;
                }
            }
            if (count instanceof Integer n && n > 0) {
                os.setField(t, buffer, "position", position + n);
            }
            return count;
        });
    }

    /**
     * A read into several buffers or a write from them. A file's fills or empties them all, as far as the file goes; a
     * socket's moves what one call for the first buffer with room does, as it may on any system.
     */
    private void several(BiConsumer<String, Natives.Model> reg, NetNatives net, boolean write) {
        reg.accept("sun/nio/ch/IOUtil." + (write ? "write" : "read") + "(Ljava/io/FileDescriptor;[Ljava/nio/ByteBuffer;IIZZILsun/nio/ch/NativeDispatcher;)J", (t, a) -> {
            int descriptor = os.fd(t, a[0]);
            List<Obj> buffers = new ArrayList<>();
            int room = 0;
            for (int i = 0; i < (Integer) a[3]; i++) {
                Obj b = (Obj) at(t, (Arr) a[1], (Integer) a[2] + i);
                buffers.add(b);
                if (!write && os.field(t, b, "isReadOnly").equals(1)) {
                    vm.throwNew(t, "java/lang/IllegalArgumentException", "Read-only buffer");
                    return null;
                }
                room += left(t, b);
            }
            if (room == 0) {
                return 0L;
            }
            if (!vm.os.files.has(descriptor)) {
                for (Obj b : buffers) {
                    if (left(t, b) > 0) {
                        Object count = write ? net.write(t, descriptor, array(t, b), start(t, b), left(t, b)) : net.read(t, descriptor, array(t, b), start(t, b), left(t, b));
                        if (count instanceof Integer n && n > 0) {
                            moved(t, b, n);
                        }
                        return count instanceof Integer n ? (Object) (long) n : count;
                    }
                }
            }
            if (!vm.visible(t, os.descriptor(descriptor))) {
                return Natives.RETRY;
            }
            try {
                byte[] bytes = write ? new byte[room] : vm.os.files.read(descriptor, room);
                int done = 0;
                for (Obj b : buffers) {
                    int n = Math.min(left(t, b), bytes.length - done);
                    if (write) {
                        System.arraycopy(os.bytes(t, array(t, b), start(t, b), n), 0, bytes, done, n);
                    } else {
                        os.store(t, array(t, b), start(t, b), java.util.Arrays.copyOfRange(bytes, done, done + n));
                    }
                    moved(t, b, n);
                    done += n;
                }
                if (write) {
                    vm.os.files.write(descriptor, bytes);
                }
                return bytes.length == 0 ? -1L : (long) bytes.length;
            } catch (Refused e) {
                vm.throwNew(t, "java/io/IOException", vm.os.says(e.why));
                return null;
            }
        });
    }

    private Object at(GuestThread t, Arr array, int index) {
        return vm.access.read(t.id, new Loc(array, index), 0, Mode.PLAIN);
    }

    private int left(GuestThread t, Obj buffer) {
        return (Integer) os.field(t, buffer, "limit") - (Integer) os.field(t, buffer, "position");
    }

    private int start(GuestThread t, Obj buffer) {
        return (Integer) os.field(t, buffer, "offset") + (Integer) os.field(t, buffer, "position");
    }

    private void moved(GuestThread t, Obj buffer, int n) {
        os.setField(t, buffer, "position", (Integer) os.field(t, buffer, "position") + n);
    }

    private Arr array(GuestThread t, Obj buffer) {
        Object hb = os.field(t, buffer, "hb");
        if (hb == null) {
            throw vm.unmodelled("a buffer outside the heap (a direct ByteBuffer) given to a channel");
        }
        return (Arr) hb;
    }

    private Arr guestBytes(GuestThread t, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        Arr array = vm.newArray(t, vm.klass("[B"), b.length);
        System.arraycopy(b, 0, (byte[]) array.data, 0, b.length);
        return array;
    }
}
