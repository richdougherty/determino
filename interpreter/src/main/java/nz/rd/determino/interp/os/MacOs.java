package nz.rd.determino.interp.os;

import java.util.Map;

/**
 * macOS. Its paths are POSIX's. Its file system is {@link Apfs}, or with -Dinterp.fs=posix {@link PosixFiles} (as if
 * every sync were D1). FileChannel.force is the full flush, F_FULLFSYNC (M1); FileDescriptor.sync is plain fsync
 * (M2), which on {@link Apfs} promises little (D5).
 *
 * <p>Sockets: {@link MacTcp}.
 *
 * <p>The java.io and java.nio.file classes stepped are the Linux image's; what the JDK's own macOS classes do
 * differently above the system calls (comparing names in their decomposed form, for one) is not modelled.
 */
public final class MacOs extends Os {
    public MacOs(String fileSystem) {
        this(new Clock(), fileSystem);
    }

    private MacOs(Clock clock, String fileSystem) {
        super(clock, switch (fileSystem == null ? "apfs" : fileSystem) {
            case "apfs" -> new Apfs(new UnixPaths(), clock, "/run", "/tmp", "/Users/run");
            case "posix" -> new PosixFiles(new UnixPaths(), clock, "/run", "/tmp", "/Users/run");
            default -> throw noSuchFileSystem(fileSystem, "macOS", "apfs, posix");
        }, new MacTcp(netQueue()));
    }

    @Override
    public String name() {
        return "Mac OS X";
    }

    @Override
    public String version() {
        return "14.6";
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
        return "/Users/run";
    }

    @Override
    public String javaHome() {
        return "/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home";
    }

    @Override
    public Map<String, String> environment() {
        return Map.of("HOME", "/Users/run", "USER", "run", "PATH", "/usr/bin:/bin", "LANG", "en_US.UTF-8");
    }

    @Override
    public FileSystem.Sync channelForce(boolean metadata) {
        return FileSystem.Sync.FULL; // M1
    }

    @Override
    public String unknownHost(String name) {
        return name + ": nodename nor servname provided, or not known";
    }
}
