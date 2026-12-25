package nz.rd.determino.interp.os;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.Unmodelled;

/**
 * Windows path names, as far as this model goes: names divided by '\' (a '/' is taken as one too), on the one drive
 * there is, C:. "C:\" is the root; a path without it is taken from the working directory. ".." is taken out of the
 * text before the file system sees it (so "x\..\y" is "y" whether or not there is an x).
 *
 * <p>Our reading throughout: no page of the spec states Windows' path syntax. Ended by name, never read as something
 * else: another drive letter, a path relative to a drive ("C:name") or to the current drive's root ("\name"), a UNC
 * name ("\\server\share"), the "\\?\" forms. Those are what the JDK's own Windows class (WinNTFileSystem) parses, and
 * that class is not in the image the referee steps.
 */
public final class WindowsPaths implements PathRules {
    @Override
    public char separator() {
        return '\\';
    }

    @Override
    public String normalize(String path) {
        String p = path.replace('/', '\\');
        if (p.startsWith("\\\\")) {
            throw new Unmodelled("a Windows UNC or device path: " + path);
        }
        p = p.replaceAll("\\\\+", "\\\\");
        if (p.startsWith("\\")) {
            throw new Unmodelled("a Windows path from the current drive's root: " + path);
        }
        if (p.length() >= 2 && p.charAt(1) == ':') {
            if (Character.toUpperCase(p.charAt(0)) != 'C') {
                throw new Unmodelled("a Windows drive other than C: " + path);
            }
            if (p.length() == 2 || p.charAt(2) != '\\') {
                throw new Unmodelled("a Windows path relative to a drive: " + path);
            }
            p = "C" + p.substring(1);
        }
        return p.length() > 3 && p.endsWith("\\") ? p.substring(0, p.length() - 1) : p;
    }

    @Override
    public List<String> names(String path, String workingDirectory) {
        String p = normalize(path);
        if (!isAbsolute(p)) {
            p = workingDirectory + "\\" + p;
        }
        List<String> names = new ArrayList<>();
        for (String name : p.substring(3).split("\\\\")) {
            if (name.equals("..")) {
                if (!names.isEmpty()) {
                    names.remove(names.size() - 1);
                }
            } else if (!name.isEmpty() && !name.equals(".")) {
                names.add(name);
            }
        }
        return names;
    }

    @Override
    public String resolve(String parent, String child) {
        String c = normalize(child);
        if (isAbsolute(c)) {
            throw new Unmodelled("a Windows path joined to an absolute one: " + parent + ", " + child);
        }
        String p = normalize(parent);
        return c.isEmpty() ? p : p.isEmpty() ? c : p.endsWith("\\") ? p + c : p + "\\" + c;
    }

    @Override
    public boolean isAbsolute(String path) {
        return path.length() >= 3 && path.charAt(1) == ':' && (path.charAt(2) == '\\' || path.charAt(2) == '/');
    }

    @Override
    public int compare(String a, String b) {
        return a.compareToIgnoreCase(b);
    }

    @Override
    public int prefixLength(String path) {
        return isAbsolute(path) ? 3 : 0;
    }
}
