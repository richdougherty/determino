import java.io.*; import java.util.*; import java.util.zip.*; import java.util.jar.*; import java.nio.file.*; import java.nio.*;
public class Zipped {
  interface Act { Object go() throws Throwable; }
  static void t(String n, Act a) { try { System.out.println(n + "=" + a.go()); } catch (Throwable e) { System.out.println(n + "! " + e); StackTraceElement[] s = e.getStackTrace(); for (int i = 0; i < Math.min(3, s.length); i++) System.out.println("   at " + s[i]); } }
  static byte[] all(InputStream in) throws IOException { ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[777]; int n; while ((n = in.read(b)) > 0) o.write(b, 0, n); in.close(); return o.toByteArray(); }
  static byte[] text(int n) { byte[] b = new byte[n]; for (int i = 0; i < n; i++) b[i] = (byte) ("the quick brown fox ".charAt(i * 7 % 20) + i / 999 % 3); return b; }
  static byte[] zip(String comment) throws IOException {
    ByteArrayOutputStream o = new ByteArrayOutputStream(); ZipOutputStream z = new ZipOutputStream(o);
    ZipEntry e = new ZipEntry("a.txt"); e.setTime(1600000000000L); e.setComment("says a"); e.setExtra(new byte[] {1, 2, 2, 0, 9, 9}); z.putNextEntry(e); z.write(text(5000)); z.closeEntry();
    e = new ZipEntry("d/"); e.setTime(1600000000000L); z.putNextEntry(e); z.closeEntry();
    e = new ZipEntry("META-INF/x"); e.setMethod(ZipEntry.STORED); byte[] s = text(300); CRC32 c = new CRC32(); c.update(s); e.setCrc(c.getValue()); e.setSize(300); e.setTime(1600000000000L); z.putNextEntry(e); z.write(s); z.closeEntry();
    if (comment != null) z.setComment(comment); z.close(); return o.toByteArray();
  }
  static String put(String n, byte[] b) throws IOException { String p = "/data/" + n; FileOutputStream f = new FileOutputStream(p); f.write(b); f.close(); return p; }
  static byte[] set(byte[] b, int at, int v) { b = b.clone(); b[at] = (byte) v; return b; }
  static int find(byte[] b, int c, int d, int from) { for (int i = from; ; i++) if (b[i] == 'P' && b[i + 1] == 'K' && b[i + 2] == c && b[i + 3] == d) return i; }
  public static void main(String[] x) throws Throwable {
    byte[] z = zip("all of it"), plain = zip(null); char[] many = new char[3000]; Arrays.fill(many, 'c');
    String p = put("a.zip", z);
    t("sizes", () -> z.length + " " + plain.length);
    t("file", () -> { ZipFile f = new ZipFile(p); String r = f.size() + " " + f.getComment() + " " + f.getName();
      for (Enumeration<? extends ZipEntry> e = f.entries(); e.hasMoreElements(); ) { ZipEntry y = e.nextElement(); byte[] b = all(f.getInputStream(y)); r += "\n " + y + " " + y.getSize() + " " + y.getCompressedSize() + " " + Long.toHexString(y.getCrc()) + " " + y.getMethod() + " " + y.getComment() + " " + Arrays.toString(y.getExtra()) + " " + y.isDirectory() + " " + b.length + " " + Arrays.hashCode(b); }
      r += "\n " + f.getEntry("nix") + " " + f.getEntry("d") + " " + f.getEntry("d/") + " " + f.getEntry("") + f.stream().count(); f.close(); return r; });
    t("closed", () -> { ZipFile f = new ZipFile(p); f.close(); f.close(); return f.getEntry("a.txt"); });
    t("closed in", () -> { ZipFile f = new ZipFile(p); InputStream i = f.getInputStream(f.getEntry("META-INF/x")); f.close(); return i.read(); });
    t("two", () -> { ZipFile f = new ZipFile(p), g = new ZipFile(p); f.close(); int n = all(g.getInputStream(g.getEntry("a.txt"))).length; g.close(); return n; });
    t("long comment", () -> { ZipFile f = new ZipFile(put("c.zip", zip(new String(many)))); return f.getComment().length() + " " + f.size(); });
    t("no comment", () -> new ZipFile(put("n.zip", plain)).getComment());
    t("empty file", () -> new ZipFile(put("e.zip", new byte[0])));
    t("none there", () -> new ZipFile("/data/nowhere.zip"));
    t("directory", () -> new ZipFile("/data"));
    t("junk", () -> new ZipFile(put("j.zip", text(1000))));
    t("short", () -> new ZipFile(put("s.zip", text(10))));
    t("end only", () -> new ZipFile(put("o.zip", Arrays.copyOfRange(plain, plain.length - 22, plain.length))).size());
    int cen = find(plain, 1, 2, 0), end = plain.length - 22;
    t("bad sig", () -> new ZipFile(put("b1.zip", set(plain, cen, 'Q'))));
    t("encrypted", () -> new ZipFile(put("b2.zip", set(plain, cen + 8, 1))));
    t("method", () -> new ZipFile(put("b3.zip", set(plain, cen + 10, 5))));
    t("name length", () -> new ZipFile(put("b4.zip", set(plain, cen + 29, 99))));
    t("name 0", () -> new ZipFile(put("b5.zip", set(plain, cen + 47, 0))));
    t("size", () -> new ZipFile(put("b6.zip", set(plain, end + 14, 99))));
    t("offset", () -> new ZipFile(put("b7.zip", set(plain, end + 17, 99))));
    t("header size", () -> new ZipFile(put("b8.zip", set(plain, cen + 32, 1))));
    t("bad local", () -> { ZipFile f = new ZipFile(put("b9.zip", set(plain, 0, 'Q'))); return f.size() + " " + f.getInputStream(f.getEntry("a.txt")).read(); });
    t("bad data", () -> { ZipFile f = new ZipFile(put("b10.zip", set(plain, 70, 255))); return all(f.getInputStream(f.getEntry("a.txt"))).length; });
    t("cut", () -> { ZipFile f = new ZipFile(put("b11.zip", set(plain, cen + 22, 99))); return all(f.getInputStream(f.getEntry("a.txt"))).length; });
    t("jar", () -> { ByteArrayOutputStream o = new ByteArrayOutputStream(); Manifest m = new Manifest(); m.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0"); m.getMainAttributes().put(new Attributes.Name("Own"), "yes"); JarOutputStream j = new JarOutputStream(o, m); j.putNextEntry(new ZipEntry("q")); j.write(1); j.close();
      JarFile f = new JarFile(put("j.jar", o.toByteArray())); return f.getManifest().getMainAttributes().getValue("Own") + " " + f.size() + " " + f.getJarEntry("q").getSize(); });
    t("stream", () -> { ZipInputStream i = new ZipInputStream(new ByteArrayInputStream(z)); String r = ""; for (ZipEntry e; (e = i.getNextEntry()) != null; ) { ByteArrayOutputStream o = new ByteArrayOutputStream(); int b; while ((b = i.read()) >= 0) o.write(b); r += e + ":" + o.size() + " "; } return r; });
    byte[] s = text(40000);
    for (int l = -1; l < 10; l += 2) { int level = l; t("deflate " + l, () -> { Deflater d = new Deflater(level, level == 3); d.setInput(s); d.finish(); byte[] o = new byte[50000]; int n = d.deflate(o); String r = n + " " + d.finished() + " " + d.getTotalIn() + " " + d.getAdler() + " " + Arrays.hashCode(Arrays.copyOf(o, n)); Inflater i = new Inflater(level == 3); i.setInput(o, 0, n); byte[] b = new byte[50000]; int m = i.inflate(b); return r + " " + m + " " + i.finished() + " " + i.getRemaining() + " " + Arrays.equals(Arrays.copyOf(b, m), s); }); }
    t("params", () -> { Deflater d = new Deflater(); d.setInput(s, 0, 20000); byte[] o = new byte[50000]; int n = d.deflate(o, 0, 50000, Deflater.SYNC_FLUSH); d.setLevel(1); d.setStrategy(Deflater.HUFFMAN_ONLY); d.setInput(s, 20000, 20000); int a = d.deflate(o, n, 50000 - n); d.finish(); int c = d.deflate(o, n + a, 50000 - n - a); return n + " " + a + " " + c + " " + d.finished() + " " + Arrays.hashCode(o); });
    t("small", () -> { Deflater d = new Deflater(); d.setInput(s); d.finish(); byte[] o = new byte[100]; int k = 0, n; while (!d.finished()) { n = d.deflate(o); k += n; } return k; });
    t("dictionary", () -> { Deflater d = new Deflater(); d.setDictionary(text(100)); d.setInput(text(500)); d.finish(); byte[] o = new byte[1000]; int n = d.deflate(o); Inflater i = new Inflater(); i.setInput(o, 0, n); byte[] b = new byte[1000]; int a = i.inflate(b); boolean need = i.needsDictionary(); int sum = i.getAdler(); i.setDictionary(text(100)); return n + " " + a + " " + need + " " + sum + " " + i.inflate(b); });
    t("wrong dictionary", () -> { Inflater i = new Inflater(); i.setDictionary(new byte[3]); return 0; });
    t("inflate junk", () -> { Inflater i = new Inflater(); i.setInput(text(50)); return i.inflate(new byte[9]); });
    t("inflate ended", () -> { Inflater i = new Inflater(); i.end(); return i.inflate(new byte[9]); });
    t("no input", () -> { Inflater i = new Inflater(); return i.inflate(new byte[9]) + " " + i.needsInput(); });
    t("level", () -> new Deflater(12));
    t("sums", () -> { CRC32 c = new CRC32(); c.update(s, 5, 30000); Adler32 a = new Adler32(); a.update(s, 5, 30000); ByteBuffer b = ByteBuffer.allocateDirect(5000); b.put(s, 0, 5000); b.position(7); c.update(b); b.position(7); a.update(b); c.update(3); a.update(3); return c.getValue() + " " + a.getValue() + " " + b.position(); });
    t("gzip", () -> { ByteArrayOutputStream o = new ByteArrayOutputStream(); GZIPOutputStream g = new GZIPOutputStream(o); g.write(s); g.close(); return o.size() + " " + Arrays.equals(all(new GZIPInputStream(new ByteArrayInputStream(o.toByteArray()))), s); });
  }
}
