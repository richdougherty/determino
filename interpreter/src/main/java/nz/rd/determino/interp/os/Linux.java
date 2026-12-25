package nz.rd.determino.interp.os;

import java.util.Map;

/**
 * Linux. Its paths are POSIX's. Its file system is {@link PosixFiles} (only what the manual pages promise), or with
 * -Dinterp.fs=ext4 {@link Ext4}. FileChannel.force is fdatasync, or fsync when the metadata is asked for (M1);
 * FileDescriptor.sync is fsync (M2). A write at a position on a descriptor opened to append appends (M13).
 * Sockets: {@link LinuxTcp}.
 */
public final class Linux extends Os {
    public Linux(String fileSystem) {
        this(new Clock(), fileSystem);
    }

    private Linux(Clock clock, String fileSystem) {
        super(clock, switch (fileSystem == null ? "posix" : fileSystem) {
            case "posix" -> new PosixFiles(new UnixPaths(), clock, "/run", "/tmp", "/home/run");
            case "ext4" -> new Ext4(new UnixPaths(), clock, "/run", "/tmp", "/home/run");
            default -> throw noSuchFileSystem(fileSystem, "Linux", "posix, ext4");
        }, new LinuxTcp(netQueue()));
        files.appendWinsOverPosition = true; // M13
    }

    @Override
    public String name() {
        return "Linux";
    }

    @Override
    public String version() {
        return "6.8.0";
    }

    @Override
    public PathRules paths() {
        return new UnixPaths();
    }

    @Override
    public char pathSeparator() {
        return ':';
    }

    @Override
    public String lineSeparator() {
        return "\n";
    }

    @Override
    public String workingDirectory() {
        return "/run";
    }

    @Override
    public String temporaryDirectory() {
        return "/tmp";
    }

    @Override
    public String homeDirectory() {
        return "/home/run";
    }

    @Override
    public String javaHome() {
        return "/usr/lib/jvm/jdk-21";
    }

    @Override
    public Map<String, String> environment() {
        return Map.of("HOME", "/home/run", "USER", "run", "PATH", "/usr/bin:/bin", "LANG", "C.UTF-8");
    }

    @Override
    public FileSystem.Sync channelForce(boolean metadata) {
        return metadata ? FileSystem.Sync.FSYNC : FileSystem.Sync.FDATASYNC; // M1
    }
}
