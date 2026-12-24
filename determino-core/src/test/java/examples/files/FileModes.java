package examples.files;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;

/** Who may do what with a file, by {@code java.io.File}'s methods and {@code Files}', and how much room the disk has. */
public final class FileModes {
    private FileModes() {}

    private static String modes(File f) throws Exception {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(f.toPath()))
                + (f.canExecute() ? " runs" : "")
                + (Files.isExecutable(f.toPath()) == f.canExecute() ? "" : " differs")
                + "\n";
    }

    public static String modes() throws Exception {
        File f = new File("tool.sh");
        f.createNewFile();
        StringBuilder out = new StringBuilder(modes(f));
        out.append(f.setExecutable(true)).append(' ').append(modes(f));
        out.append(f.setExecutable(true, false)).append(' ').append(modes(f));
        out.append(f.setReadOnly()).append(' ').append(modes(f));
        out.append(f.setWritable(true)).append(' ').append(modes(f));
        out.append(f.setExecutable(false, false)).append(' ').append(modes(f));
        out.append(f.setReadable(true, false)).append(' ').append(modes(f));
        f.setExecutable(true);
        f.delete();
        f.createNewFile();
        out.append("another ").append(modes(f));
        File none = new File("none");
        return out.append(none.setExecutable(true)).append(none.setReadable(false)).append(none.getFreeSpace()).toString();
    }

    public static String unreadable() throws Exception {
        File f = new File("secret");
        f.createNewFile();
        return "" + f.setReadable(false, false);
    }

    public static String room() {
        return Arrays.stream(File.listRoots())
                .map(r -> r + " " + r.getTotalSpace() + " " + r.getFreeSpace() + " " + r.getUsableSpace())
                .toList()
                .toString();
    }
}
