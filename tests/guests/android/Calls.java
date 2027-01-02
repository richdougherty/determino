import java.lang.reflect.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
/** The system calls of Android's library that few programs make: what each answers, or throws. */
public class Calls {
    static String show(Object o) {
        if (o == null) return "null";
        if (o.getClass().isArray()) { StringBuilder b = new StringBuilder(o.getClass().getComponentType().getSimpleName() + "["); int n = Array.getLength(o); for (int i = 0; i < Math.min(n, 12); i++) b.append(i > 0 ? ", " : "").append(show(Array.get(o, i))); return b + (n > 12 ? ", … " + n : "") + "]"; }
        if (o.getClass().getName().startsWith("dalvik.") || o.getClass().getName().startsWith("android.")) { StringBuilder b = new StringBuilder(o.getClass().getName() + "{"); for (Field f : o.getClass().getDeclaredFields()) if (!Modifier.isStatic(f.getModifiers())) try { f.setAccessible(true); b.append(f.getName() + "=" + show(f.get(o)) + " "); } catch (Exception e) { b.append(f.getName() + " " + e); } return b + "}"; }
        return o instanceof String ? "\"" + o + "\"" : o.toString().replaceAll("@[0-9a-f]+", "@");
    }
    static Object call(Object on, String c, String n, Object... a) {
        String says; Object r = null;
        try {
            Class<?> k = Class.forName(c); Method m = null;
            for (Method x : k.getDeclaredMethods()) if (x.getName().equals(n) && x.getParameterCount() == a.length) { if (fits(x, a)) m = x; }
            if (m == null) says = "no such method"; else { m.setAccessible(true); r = m.invoke(on, a); says = show(r); }
        } catch (InvocationTargetException e) { says = "threw " + e.getCause() + (e.getCause().getCause() == null ? "" : " by " + e.getCause().getCause()); } catch (Throwable t) { says = "! " + t; }
        if (says != null) says = says.replaceAll("( pid=)[0-9]+", "$1N").replaceAll("(st_[acm]tim=)[^}]*\\}", "$1T").replaceAll("(st_([acm]time|ino|dev|blksize|blocks)=)[0-9]+", "$1N");
        System.out.println(c.substring(c.lastIndexOf('.') + 1) + "." + n + show(a).substring(6) + " = " + says); return r;
    }
    static boolean fits(Method m, Object[] a) { Class<?>[] p = m.getParameterTypes(); for (int i = 0; i < p.length; i++) if (!p[i].isPrimitive() && a[i] != null && !p[i].isInstance(a[i])) return false; return true; }

    static final String O = "android.system.Os", L = "libcore.io.Linux";
    static Object linux, libcore;
    static Object os(String n, Object... a) { return call(linux, L, n, a); }
    static Object quiet(String n, Object... a) { PrintStream o = System.out; try { System.setOut(new PrintStream(OutputStream.nullOutputStream())); return os(n, a); } finally { System.setOut(o); } }
    static FileDescriptor open(String p, int f) { return (FileDescriptor) quiet("open", p, f, 0644); }
    static Object make(String c, Object... a) throws Exception { Class<?> k = Class.forName(c); for (Constructor<?> x : k.getDeclaredConstructors()) if (x.getParameterCount() == a.length) { x.setAccessible(true); return x.newInstance(a); } return null; }
    static String text(byte[] b, int n) { return n < 0 ? "" + n : new String(b, 0, n); }
    public static void main(String[] a) throws Throwable {
        Constructor<?> k = Class.forName(L).getDeclaredConstructor(); k.setAccessible(true); linux = k.newInstance();
        String d = System.getProperty("dir", "/data") + "/calls"; new File(d).mkdir(); String f = d + "/f"; try (FileOutputStream o = new FileOutputStream(f)) { o.write("hello world".getBytes()); }
        FileDescriptor r = open(f, 0), w = open(f, 2);
        os("getpwnam", "root"); os("getpwnam", "system"); os("getpwnam", "nobody"); os("getpwnam", "u0_a1"); os("getpwnam", "nope"); os("getpwnam", new Object[] { null }); os("getpwnam", "");
        os("getpwuid", 0); os("getpwuid", 1000); os("getpwuid", 10001); os("getpwuid", 77);
        os("android_fdsan_get_owner_tag", r); os("android_fdsan_get_tag_type", 0L); os("android_fdsan_get_tag_type", 3L << 56); os("android_fdsan_get_tag_type", 5L << 56); os("android_fdsan_get_tag_type", 255L << 56); os("android_fdsan_get_tag_value", 5L << 56 | 9);
         os("dladdr", 0L);
        os("getpgid", 99999); os("setpgid", 99999, 0); os("umask", 027); os("umask", 022); os("umask", 01777);
        for (String n : new String[] { "lo", "no0" }) { FileDescriptor u = (FileDescriptor) quiet("socket", 2, 2, 0); os("ioctlFlags", u, n); os("ioctlInetAddress", u, 0x8915, n); os("ioctlMTU", u, n); if (n.equals("no0")) os("setsockoptIfreq", u, 1, 25, n); }
        os("ioctlRet", r, 0x5401); os("isatty", r); os("tcdrain", r); os("tcsendbreak", r, 0);
        FileDescriptor m = (FileDescriptor) os("memfd_create", "mine", 1); byte[] b = new byte[20]; if (m != null) { System.out.println(os("writeBytes", m, "abcdef".getBytes(), 0, 6)); os("lseek", m, 0L, 0); os("readBytes", m, b, 0, 20); os("fstat", m); } os("memfd_create", "x", -1);
        os("posix_fallocate", w, 0L, 5L); System.out.println(new File(f).length()); os("posix_fallocate", w, 8L, 12L); System.out.println(new File(f).length()); os("posix_fallocate", w, -1L, 12L); os("posix_fallocate", w, 0L, 0L); os("posix_fallocate", r, 0L, 10L); os("ftruncate", w, 11L);
        for (int o : new int[] { 3, 4, 15, 16, 21, 23, 39, 999 }) { if (o == 15) continue; os("prctl", o, o == 4 ? 1L : 0L, 0L, 0L, 0L); }
        os("prctl", 4, 7L, 0L, 0L, 0L);
        b = new byte[6]; byte[] c = new byte[10]; ByteBuffer z = ByteBuffer.allocateDirect(8);
        os("readv", r, new Object[] { b, z, c }, new int[] { 1, 0, 0 }, new int[] { 2, 3, 10 }); System.out.println(Arrays.toString(b) + Arrays.toString(c) + z.get(0) + z.get(2)); os("readv", r, new Object[] { b }, new int[] { 0 }, new int[] { 2 }); os("readv", r, new Object[0], new int[0], new int[0]);
        os("lseek", w, 0L, 0); os("writev", w, new Object[] { "HE".getBytes(), z, "xyz".getBytes() }, new int[] { 0, 1, 2 }, new int[] { 2, 2, 1 }); System.out.println(new String(new FileInputStream(f).readAllBytes()).replace((char) 0, '0')); os("writev", r, new Object[] { b }, new int[] { 0 }, new int[] { 2 });
        FileDescriptor t = open(d + "/t", 0102); Object at = make("android.system.Int64Ref", 3L); os("sendfile", t, r, at, 4L); System.out.println(show(at)); os("lseek", r, 2L, 0); os("sendfile", t, r, null, 100L); os("sendfile", t, r, null, 100L); System.out.println(new String(new FileInputStream(d + "/t").readAllBytes()).replace((char) 0, '0')); os("sendfile", r, t, null, 1L); os("sendfile", t, r, make("android.system.Int64Ref", -1L), 1L);
        for (String n : new String[] { "setuid", "seteuid", "setgid", "setegid" }) os(n, 0); os("setreuid", -1, -1); os("setregid", 0, 0); os("setuid", -1);
        os("getenv", "GRIND"); os("setenv", "GRIND", "one", true); os("getenv", "GRIND"); os("setenv", "GRIND", "two", false); os("getenv", "GRIND"); System.out.println(System.getenv("GRIND") + " " + System.getenv().get("GRIND")); os("setenv", "GRIND", "two", true); System.out.println(System.getenv("GRIND")); os("unsetenv", "GRIND"); os("getenv", "GRIND"); os("setenv", "", "x", true); os("setenv", "a=b", "x", true); os("setenv", null, "x", true); os("setenv", "q", null, true); os("unsetenv", "a=b"); os("unsetenv", "nothere"); os("unsetenv", "");
        FileDescriptor p = new FileDescriptor(), q = new FileDescriptor(); os("socketpair", 1, 1, 0, p, q); os("writeBytes", p, "over".getBytes(), 0, 4); b = new byte[9]; os("readBytes", q, b, 0, 9); os("writeBytes", q, "back".getBytes(), 0, 4); os("recvfromBytes", p, b, 0, 9, 0, null); os("getsockname", p); os("getpeername", p); os("getsockoptUcred", p, 1, 17); os("recvfromNoThrow", p, b, 0, 9, 0x40, null); os("readNoThrow", p, new byte[0], 0, 0); os("close", q); os("readBytes", p, b, 0, 9); os("writeBytes", p, b, 0, 1); os("socketpair", 2, 1, 0, p, q); os("socketpair", 1, 77, 0, p, q); os("socketpair", 1, 1, 0, null, q);
        os("waitpid", 99999, make("android.system.Int32Ref", 0), 0); os("waitpid", -1, null, 1); os("waitpid", -1, null, 1 << 20);
        os("mkfifo", d + "/f", 0644); os("mkfifo", "/no/fifo", 0644);
        os("execv", "/no", new String[] { "no" }); os("execve", d, new String[] { "no" }, new String[0]); os("execv", new Object[] { null, null });
        long at2 = (Long) quiet("mmap", 0L, 8192L, 3, 0x22, null, 0L); if (at2 != 0) { os2("madvise", at2, 8192L, 3); byte[] v = new byte[2]; os2("madvise", at2, 8192L, 999); os2("madvise", 5L, 10L, 4); os2("munmap", at2, 8192L); }
        os("splice", r, null, t, null, 5L, 0);
        os("setxattr", f, "user.a", "one".getBytes(), 0); os("getxattr", f, "user.a"); os("setxattr", f, "user.a", "two".getBytes(), 1); os("setxattr", f, "user.b", "two".getBytes(), 2); os("setxattr", f, "bad", "x".getBytes(), 0); os("listxattr", f); os("getxattr", f, "user.b"); os("getxattr", "/no", "user.b"); os("removexattr", f, "user.a"); os("removexattr", f, "user.a"); os("listxattr", f);
        for (String x : new String[] { "fifo", "t", "f" }) new File(d + "/" + x).delete(); new File(d).delete();
    }
    static void os2(String n, long x, Object... a) { Object[] b = new Object[a.length + 1]; b[0] = x; System.arraycopy(a, 0, b, 1, a.length); String s = told(() -> call(linux, L, n, b)); System.out.print(s.replace(x + ",", "AT,")); }
    static String told(Runnable r) { PrintStream o = System.out; ByteArrayOutputStream b = new ByteArrayOutputStream(); System.setOut(new PrintStream(b)); try { r.run(); } finally { System.setOut(o); } return b.toString(); }
}
