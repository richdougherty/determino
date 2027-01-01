/** A class file of a Java that isn't there yet. */
public class TooNew extends ClassLoader {
    public static void main(String[] a) {
        int java = Runtime.version().feature();
        try {
            new TooNew().defineClass("Later", new byte[] { (byte) 0xca, (byte) 0xfe, (byte) 0xba, (byte) 0xbe, 0, 0, 0, 99, 0, 1 }, 0, 10);
        } catch (Error e) {
            System.out.println(e.toString().replace("" + (java + 44) + ".", "NEWEST.").replace("Java " + java, "Java THIS"));
        }
    }
}
