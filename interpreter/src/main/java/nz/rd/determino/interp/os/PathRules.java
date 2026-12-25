package nz.rd.determino.interp.os;

import java.util.List;

/**
 * How an operating system reads a path name: the one part of a file system's behaviour that is text only. The file
 * system asks for {@link #names}; the rest is what java.io.File asks of its platform class, for an operating system
 * whose own class of the JDK is not in the image the referee steps (see {@link Windows}).
 */
public interface PathRules {
    char separator();

    /** The names from the root down to the file, for an absolute path or one taken from the working directory; ".." among them if the file system is to follow it. */
    List<String> names(String path, String workingDirectory);

    /** The path as java.io.File keeps it: one separator between names, none at the end. */
    String normalize(String path);

    String resolve(String parent, String child);

    boolean isAbsolute(String path);

    /** Orders two paths as java.io.File does; 0 if they are equal to it. */
    int compare(String a, String b);

    /** How much of a normal path is its root. */
    int prefixLength(String path);
}
