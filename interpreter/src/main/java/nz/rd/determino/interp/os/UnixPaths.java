package nz.rd.determino.interp.os;

import java.util.ArrayList;
import java.util.List;

/**
 * POSIX path names: names divided by '/', a leading '/' is the root, "." is the directory itself. ".." is left in the
 * names for the file system to follow, since on a POSIX system it is looked up like any name (so "x/../y" needs x).
 */
public final class UnixPaths implements PathRules {
    @Override
    public char separator() {
        return '/';
    }

    @Override
    public List<String> names(String path, String workingDirectory) {
        List<String> names = new ArrayList<>();
        for (String name : ((isAbsolute(path) ? "" : workingDirectory + "/") + path).split("/")) {
            if (!name.isEmpty() && !name.equals(".")) {
                names.add(name);
            }
        }
        return names;
    }

    @Override
    public String normalize(String path) {
        String p = path.replaceAll("/+", "/");
        return p.length() > 1 && p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
    }

    @Override
    public String resolve(String parent, String child) {
        return child.isEmpty() ? parent : normalize(parent + "/" + child);
    }

    @Override
    public boolean isAbsolute(String path) {
        return path.startsWith("/");
    }

    @Override
    public int compare(String a, String b) {
        return a.compareTo(b);
    }

    @Override
    public int prefixLength(String path) {
        return isAbsolute(path) ? 1 : 0;
    }
}
