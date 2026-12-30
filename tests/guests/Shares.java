/** Three things that a thread shares without any order: an object, one with a final field, and a long. */
public class Shares {
    static class Box { int size; Box() { size = 42; } }
    static class Fixed { final int size; Fixed() { size = 42; } }
    static Box box; static Fixed fixed; static long wide;
    static void write() {
        box = new Box();
        fixed = new Fixed();
        wide = -1L;
    }
    static void read() {
        Box b = box; Fixed f = fixed; long w = wide;
        System.out.println((b == null ? "no box" : "box " + b.size) + ", " + (f == null ? "no fixed" : "fixed " + f.size) + ", wide " + w);
    }
    public static void main(String[] a) throws Exception {
        Thread w = new Thread(Shares::write, "writer"), r = new Thread(Shares::read, "reader");
        w.start(); r.start(); w.join(); r.join();
    }
}
