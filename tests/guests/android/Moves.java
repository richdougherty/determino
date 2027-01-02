import java.lang.reflect.*;
import java.nio.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
/** Bytes moved between buffers of all kinds, those with a place in common too; a file's own attributes. */
public class Moves {
  static String all(ByteBuffer b) { StringBuilder s = new StringBuilder(); ByteBuffer c = b.duplicate(); c.clear(); while (c.hasRemaining()) s.append((char) c.get()); return s + " " + b.position() + "-" + b.limit(); }
  static ByteBuffer of(boolean direct, String s) { ByteBuffer b = direct ? ByteBuffer.allocateDirect(s.length()) : ByteBuffer.allocate(s.length()); b.put(s.getBytes()); b.clear(); return b; }
  public static void main(String[] a) throws Exception {
    for (boolean x : new boolean[] {false, true}) for (boolean y : new boolean[] {false, true}) {
      ByteBuffer to = of(x, "0123456789abcdef"), from = of(y, "ABCDEFGHIJ");
      to.position(3); from.position(2).limit(7); to.put(from); System.out.println(x + " " + y + " " + all(to) + " " + all(from));
      from.clear(); from.position(3); ByteBuffer part = from.slice(); to.put(part); System.out.println(all(to) + " " + all(part));
      to.clear(); to.put(5, of(y, "vwxyz"), 1, 3); System.out.println(all(to));
      try { to.put(to); } catch (IllegalArgumentException e) { System.out.println(e); } try { to.position(14); to.put(of(y, "long")); } catch (BufferOverflowException e) { System.out.println(e + " " + to.position()); }
      try { to.asReadOnlyBuffer().put(of(y, "x")); } catch (ReadOnlyBufferException e) { System.out.println(e); }
      ByteBuffer ro = of(y, "readonly").asReadOnlyBuffer(); to.clear(); to.put(ro); System.out.println(all(to));
    }
    for (boolean d : new boolean[] {false, true}) {
      ByteBuffer b = of(d, "0123456789"), c = b.duplicate(); b.position(3); c.limit(6); b.put(c); System.out.println(all(b)); c.clear(); c.position(4); b.clear(); b.put(c); System.out.println(all(b)); b.position(7); b.compact(); System.out.println(all(b));
    }
    Method m = Class.forName("libcore.io.Memory").getMethod("memmove", Object.class, int.class, Object.class, int.class, long.class);
    byte[] bytes = "abcdefgh".getBytes(); ByteBuffer direct = of(true, "........");
    m.invoke(null, bytes, 2, bytes, 0, 5L); System.out.println(new String(bytes)); m.invoke(null, direct, 1, bytes, 3, 4L); System.out.println(all(direct)); m.invoke(null, bytes, 0, direct, 0, 0L); m.invoke(null, direct, 0, direct, 1, 6L); System.out.println(all(direct));
    for (int i = 0; i < 2; i++) try { m.invoke(null, i == 0 ? null : bytes, 0, i == 0 ? bytes : null, 0, 1L); } catch (InvocationTargetException e) { System.out.println(e.getCause()); }
    Path p = Paths.get("/data/moves.txt"); Files.write(p, "x".getBytes());
    UserDefinedFileAttributeView v = Files.getFileAttributeView(p, UserDefinedFileAttributeView.class);
    try {
      System.out.println(v.list() + " " + v.write("one", ByteBuffer.wrap("first".getBytes())) + v.write("two", of(true, "second!"))); List<String> names = new ArrayList<>(v.list()); Collections.sort(names); System.out.println(names + " " + v.size("one") + " " + v.size("two"));
      ByteBuffer b = ByteBuffer.allocate(10), e = ByteBuffer.allocateDirect(10); System.out.println(v.read("one", b) + all(b).trim() + v.read("two", e) + e.position()); v.write("one", ByteBuffer.wrap("other".getBytes())); v.delete("two"); System.out.println(v.list() + Arrays.toString((byte[]) Files.getAttribute(p, "user:one")));
    } catch (Throwable e) { System.out.println(e); }
    for (int i = 0; i < 4; i++) try { switch (i) { case 0: v.size("none"); break; case 1: v.delete("none"); break; case 2: v.read("one", ByteBuffer.allocate(2)); break; case 3: v.read("none", ByteBuffer.allocate(2)); } } catch (Throwable e) { System.out.println(e); }
    Files.delete(p);
  }
}
