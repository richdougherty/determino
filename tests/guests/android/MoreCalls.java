import java.lang.reflect.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
/** Messages, sockets with a path or a pair of them, memory without a file, what goes between files, and users. */
public class MoreCalls {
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
    static Object msg(Object name, ByteBuffer... b) throws Exception { return make("android.system.StructMsghdr", name, b, null, 0); }
    static ByteBuffer heap(String s) { return ByteBuffer.wrap(s.getBytes()); }
    static ByteBuffer direct(String s) { ByteBuffer b = ByteBuffer.allocateDirect(s.length()); b.put(s.getBytes()).flip(); return b; }
    static String all(ByteBuffer b) { StringBuilder s = new StringBuilder(); for (int i = 0; i < b.capacity(); i++) s.append((char) b.get(i)); return s.toString().replace((char) 0, '.'); }
    static FileDescriptor[] pair() { FileDescriptor[] p = { new FileDescriptor(), new FileDescriptor() }; quiet("socketpair", 1, 1, 0, p[0], p[1]); return p; }
    static Object field(Object o, String n) throws Exception { Field f = o.getClass().getDeclaredField(n); f.setAccessible(true); return f.get(o); }
    public static void main(String[] a) throws Throwable {
        Constructor<?> k = Class.forName(L).getDeclaredConstructor(); k.setAccessible(true); linux = k.newInstance();
        String d = "/data/morecalls"; new File(d).mkdir();
        FileDescriptor[] p = pair();
        os("sendmsg", p[0], msg(null, heap("one"), direct("two"), heap("")), 0);
        ByteBuffer x = ByteBuffer.allocate(2), y = ByteBuffer.allocateDirect(3), z = ByteBuffer.allocate(4);
        Object m = msg(null, x, y, z); os("recvmsg", p[1], m, 0); System.out.println(all(x) + all(y) + all(z) + " " + show(field(m, "msg_flags")));
        os("recvmsgNoThrow", p[1], m, 64); os("recvmsg", p[1], m, 64); ByteBuffer late = heap("abcdef"); late.position(2); os("sendmsg", p[0], msg(null, late), 0);
        byte[] b = new byte[9]; os("recvfromBytes", p[1], b, 0, 9, 2, null); os("recvfromBytes", p[1], b, 1, 2, 0, null); os("recvfromBytes", p[1], b, 1, 8, 0, null);
        InetSocketAddress got = new InetSocketAddress(5); os("sendmsg", p[0], msg(null, heap("q")), 0); os("recvmsg", p[1], msg(got, x), 0); os("sendmsg", p[0], msg(null, heap("q")), 0); os("recvmsgNoThrow", p[1], msg(got, x), 0);
        os("close", p[1]); os("sendmsg", p[0], msg(null, heap("x")), 0); os("recvmsg", p[0], msg(null, x), 0);
        InetAddress l = InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 });
        FileDescriptor u = (FileDescriptor) quiet("socket", 2, 2, 0), v = (FileDescriptor) quiet("socket", 2, 2, 0); quiet("bind", u, l, 5001); quiet("bind", v, l, 5002);
        InetSocketAddress to = (InetSocketAddress) quiet("getsockname", v), from = (InetSocketAddress) quiet("getsockname", u);
        os("sendmsg", u, msg(new InetSocketAddress(to.getAddress(), to.getPort()), heap("data"), heap("gram")), 0);
        got = new InetSocketAddress(5); x = ByteBuffer.allocate(6); System.out.println(quiet("recvmsg", v, msg(got, x), 0) + " " + all(x) + " " + got.getAddress() + " " + (got.getPort() == from.getPort()));
        os("recvmsgNoThrow", v, msg(got, x), 64); got = new InetSocketAddress(5); os("recvfromNoThrow", v, b, 0, 9, 64, got);
        os("sendmsg", u, msg(null, heap("x")), 0);
        quiet("sendmsg", u, msg(new InetSocketAddress(to.getAddress(), to.getPort()), heap("hello")), 0); System.out.println(quiet("recvfromNoThrow", v, b, 2, 7, 0, got) + " " + new String(b, 2, 5) + " " + (got.getPort() == from.getPort()));
        Class<?> c = Class.forName("android.system.UnixSocketAddress"); Method n = c.getMethod("createFileSystem", String.class); Object at = n.invoke(null, d + "/s");
        FileDescriptor s = (FileDescriptor) quiet("socket", 1, 1, 0), t = (FileDescriptor) quiet("socket", 1, 1, 0); os("connect", t, at); os("bind", s, at); os("bind", t, at); os("connect", t, at); os("listen", s, 3); os("getpeername", t); os("getsockname", t); os("connect", t, at); os("getpeername", t); os("getsockname", t); os("getsockname", s);
        FileDescriptor e = (FileDescriptor) quiet("accept", s, null); os("getpeername", e); os("getsockname", e); os("sendmsg", t, msg(null, heap("by path")), 0); b = new byte[9]; os("recvfromBytes", e, b, 0, 9, 0, null); System.out.println(new String(b, 0, 7)); os("getsockoptUcred", s, 1, 17); os("connect", t, at);
        long g = (Long) quiet("mmap", 0L, 8192L, 3, 0x22, null, 0L); System.out.println(g != 0); quiet("munmap", g, 8192L); os("mmap", 0L, 8192L, 3, 2, null, 0L);
        FileDescriptor r = open(d + "/f", 0102); os("writeBytes", r, "0123456789".getBytes(), 0, 10); FileDescriptor[] i = new FileDescriptor[] { null, null }; Object w = quiet("pipe2", 0);
        FileDescriptor in = (FileDescriptor) Array.get(w, 0), out = (FileDescriptor) Array.get(w, 1); Object ref = make("android.system.Int64Ref", 3L);
        os("splice", r, ref, out, null, 4L, 0); System.out.println(show(ref)); b = new byte[9]; os("readBytes", in, b, 0, 9); os("lseek", r, 1L, 0); os("splice", r, null, out, null, 3L, 0); os("splice", in, null, r, make("android.system.Int64Ref", 9L), 50L, 0); os("lseek", r, 0L, 1); System.out.println(new File(d + "/f").length()); os("splice", in, make("android.system.Int64Ref", 9L), r, null, 50L, 0); os("splice", r, null, out, null, 0L, 0);
        os("nativeUmaskImpl", 0); new File(d + "/open").createNewFile(); os("mkdir", d + "/dir", 0777); os("umask", 077); new File(d + "/shut").createNewFile(); for (String f : new String[] { "open", "dir", "shut" }) System.out.println(f + " " + Integer.toOctalString((Integer) field(quiet("stat", d + "/" + f), "st_mode")));
        for (Object name : new Object[] { "u10_system", "u0_system", "u10_a5", "u1_i7", "oem_2950", "oem_1", "u0_a10000", "everybody", "u10_root", "uu", "u_a", "u99999_a1" }) os("getpwnam", name); for (int id : new int[] { 1001000, 2950, 5001, 90007, 1010005, 9998, 123456789, -1, 20000, 100000 }) os("getpwuid", id);
    }
}
