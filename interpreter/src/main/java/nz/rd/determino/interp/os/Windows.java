package nz.rd.determino.interp.os;

import java.util.Map;

/**
 * Windows. Its file system is {@link Ntfs}; its paths are {@link WindowsPaths}; lines end "\r\n".
 * FileChannel.force and FileDescriptor.sync are both FlushFileBuffers (M1; D8), here the plain sync of {@link Ntfs}.
 *
 * <p><b>The boundary.</b> The java.io and java.nio classes the referee steps come from the JDK image it runs on, and
 * that image has the Unix classes (java.io.UnixFileSystem, sun.nio.fs.Unix*), not Windows' (WinNTFileSystem,
 * sun.nio.fs.Windows*). What differs because the <em>system</em> behaves differently is modelled here and in
 * {@link Ntfs}, under the Unix classes: open files keeping their names, names alike but for case, flushes, the
 * system's words for a refusal, the separators. What differs because the <em>JDK's Windows classes</em> do something
 * else is modelled only for java.io.File's path handling, where {@link WindowsPaths} is put in the Unix class's
 * place, and only as far as that class goes (one drive; the rest ends by name). java.nio.file (Path, Files) on
 * Windows ends by name: its path class is WindowsPath, which is not there to step.
 *
 * <p>Our reading: File.renameTo does not replace a file that has the new name (the plain move of Windows refuses;
 * Files.move with ATOMIC_MOVE is the call that replaces: M5). The facts page mac-windows.md has it only for a name
 * whose file is open (false, however opened), which this agrees with and does not settle.
 *
 * <p>Sockets: {@link WindowsTcp}; and the JDK's SocketChannel here ends its output before it closes.
 */
public final class Windows extends Os {
    public Windows(String fileSystem) {
        this(new Clock(), fileSystem);
    }

    private Windows(Clock clock, String fileSystem) {
        super(clock, switch (fileSystem == null ? "ntfs" : fileSystem) {
            case "ntfs" -> new Ntfs(new WindowsPaths(), clock, "C:\\run", "C:\\Temp", "C:\\Users\\run");
            default -> throw noSuchFileSystem(fileSystem, "Windows", "ntfs");
        }, new WindowsTcp(netQueue()));
    }

    @Override
    public String name() {
        return "Windows 11";
    }

    @Override
    public String version() {
        return "10.0";
    }

    @Override
    public PathRules paths() {
        return new WindowsPaths();
    }

    @Override
    public char pathSeparator() {
        return ';';
    }

    @Override
    public String lineSeparator() {
        return "\r\n";
    }

    @Override
    public String workingDirectory() {
        return "C:\\run";
    }

    @Override
    public String temporaryDirectory() {
        return "C:\\Temp";
    }

    @Override
    public String homeDirectory() {
        return "C:\\Users\\run";
    }

    @Override
    public String javaHome() {
        return "C:\\Program Files\\Java\\jdk-21";
    }

    @Override
    public Map<String, String> environment() {
        return Map.of("USERPROFILE", "C:\\Users\\run", "USERNAME", "run", "Path", "C:\\Windows\\System32", "TEMP", "C:\\Temp");
    }

    @Override
    public boolean pathsAreTheSteppedJdks() {
        return false;
    }

    @Override
    public FileSystem.Sync channelForce(boolean metadata) {
        return FileSystem.Sync.FSYNC; // M1: FlushFileBuffers
    }

    @Override
    public boolean channelsEndOutputBeforeClose() {
        return true;
    }

    @Override
    public boolean renameReplaces() {
        return false;
    }

    @Override
    public String says(FileSystem.Why why) {
        return switch (why) {
            case NO_SUCH_FILE -> "The system cannot find the file specified";
            case EXISTS -> "The file exists";
            case NOT_A_DIRECTORY -> "The system cannot find the path specified";
            case IS_A_DIRECTORY, DENIED -> "Access is denied";
            case NOT_EMPTY -> "The directory is not empty";
            case IN_USE -> "The process cannot access the file because it is being used by another process";
            case BAD_DESCRIPTOR -> "The handle is invalid";
            // Never told here: Ntfs refuses a failing or full disk by name, neither having been measured on Windows.
            case IO_ERROR, NO_SPACE -> super.says(why);
            case INVALID -> "The parameter is incorrect";
            case AFTER_CRASH -> "handle from before the power failed";
        };
    }

    @Override
    public String unknownHost(String name) {
        return "No such host is known (" + name + ")";
    }

    @Override
    String programRoot() {
        return "C:";
    }
}
