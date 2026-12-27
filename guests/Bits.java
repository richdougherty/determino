import jdk.internal.misc.Unsafe;

/** What a program can see of how wide its JVM is, beside where fields are. */
public class Bits {
    public static void main(String[] args) throws Exception {
        System.out.println(System.getProperty("os.arch") + " " + System.getProperty("sun.arch.data.model"));
        System.out.println(Unsafe.getUnsafe().addressSize() + " bytes, " + Unsafe.ADDRESS_SIZE);
        int hashes = 0;
        for (int i = 0; i < 300; i++) {
            hashes |= new Object().hashCode();
        }
        System.out.println(Integer.toHexString(hashes));
        // Kept by an address, and read back.
        Unsafe u = Unsafe.getUnsafe();
        long at = u.allocateMemory(16);
        u.putAddress(at, at);
        System.out.println(u.getAddress(at) == at);
        u.freeMemory(at);
        Thread t = Thread.ofVirtual().unstarted(() -> System.out.println(Thread.currentThread().isVirtual()));
        t.start();
        t.join();
        System.out.println(t.getClass().getName());
        System.out.println("\u00e4\u20ac".length() + " " + "a\u00e4".getBytes("UTF-16LE").length);
    }
}
