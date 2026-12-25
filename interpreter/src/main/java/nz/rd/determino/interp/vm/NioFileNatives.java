package nz.rd.determino.interp.vm;

import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;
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

    private NioFileNatives(Machine vm, OsNatives os) {
        this.vm = vm;
        this.os = os;
    }

    static void register(Machine vm, OsNatives os, BiConsumer<String, Natives.Model> reg) {
        new NioFileNatives(vm, os).register(reg);
    }

    /** The error number the stepped (Linux) classes know a refusal by. */
    private static int errno(Why why) {
        return switch (why) {
            case NO_SUCH_FILE -> 2;
            case IO_ERROR, AFTER_CRASH -> 5;
            case BAD_DESCRIPTOR -> 9;
            case DENIED -> 13;
            case IN_USE -> 16;
            case EXISTS -> 17;
            case NOT_A_DIRECTORY -> 20;
            case IS_A_DIRECTORY -> 21;
            case INVALID -> 22;
            case NO_SPACE -> 28;
            case NOT_EMPTY -> 39;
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

    private void attributes(GuestThread t, Object into, FileSystem.Facts f) throws Refused {
        if (f == null) {
            throw new Refused(Why.NO_SUCH_FILE);
        }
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

        // The flags are the Linux image's: 0, 1, 2 read, write, both; 0100 create; 0200 exclusive; 01000 truncate; 02000 append; 010000 (in both "sync" flags) each write is a sync.
        // NIO opens with leave for others to delete (files.md M12): the last flag.
        onPath(reg, "open(Lsun/nio/fs/UnixPath;II)I", true, (t, a) -> {
            int flags = (Integer) a[1];
            int access = flags & 3;
            return vm.os.files.open(path(t, a[0]), new How(access != 1, access != 0, (flags & 0100) != 0, (flags & 0200) != 0, (flags & 01000) != 0, (flags & 02000) != 0, (flags & 010000) != 0, true));
        });
        os.file(reg, d + "close0(I)V", io, (t, a) -> os.descriptor((Integer) a[0]).and(OsNatives.FILES, OsNatives.NAMES, true), (t, a) -> {
            vm.os.files.close((Integer) a[0]);
            return null;
        });
        OsNatives.FileOp stat = (t, a) -> {
            attributes(t, a[1], vm.os.files.facts(path(t, a[0])));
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
                attributes(t, a[1], vm.os.files.facts(path));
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
            return vm.os.files.facts(path) == null ? errno(Why.NO_SUCH_FILE) : 0;
        });
        reg.accept(d + "fstat0(ILsun/nio/fs/UnixFileAttributes;)V", (t, a) -> {
            throw vm.unmodelled("a file's attributes by its descriptor");
        });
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
            throw vm.unmodelled("a path's real form (Path.toRealPath)");
        });

        // ---- channels ----
        String fd = "sun/nio/ch/UnixFileDispatcherImpl.";
        OsNatives.Touches ofDescriptor = (t, a) -> os.descriptor(os.fd(t, a[0]));
        os.file(reg, fd + "size0(Ljava/io/FileDescriptor;)J", io, ofDescriptor, (t, a) -> vm.os.files.size(os.fd(t, a[0])));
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
        os.file(reg, fd + "force0(Ljava/io/FileDescriptor;Z)I", io, (t, a) -> os.descriptor(os.fd(t, a[0])).and(OsNatives.FILES, OsNatives.NAMES, true), (t, a) -> {
            vm.os.files.sync(os.fd(t, a[0]), vm.os.channelForce((Integer) a[1] != 0));
            return 0;
        });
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
        reg.accept("sun/nio/ch/IOUtil.read" + buffered, (t, a) -> {
            int descriptor = os.fd(t, a[0]);
            Obj buffer = (Obj) a[1];
            int position = (Integer) os.field(t, buffer, "position");
            int room = (Integer) os.field(t, buffer, "limit") - position;
            int offset = (Integer) os.field(t, buffer, "offset") + position;
            Object count;
            if (!vm.os.files.has(descriptor)) {
                count = net.read(t, descriptor, array(t, buffer), offset, room);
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
                count = net.write(t, descriptor, array(t, buffer), offset, length);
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
