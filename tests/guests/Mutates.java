import java.lang.reflect.Field;

/** A final field of an object is set by reflection: what JDK 28 says to it, by the options for it. */
public class Mutates {
    final int number = 1;
    static final int fixed = 1;

    public static void main(String[] args) throws Exception {
        Mutates m = new Mutates();
        Field f = Mutates.class.getDeclaredField("number");
        f.setAccessible(true);
        for (int i = 0; i < 2; i++) {
            try {
                f.setInt(m, 2 + i);
                System.out.println("set: " + f.getInt(m));
            } catch (Exception e) {
                System.out.println(e);
            }
        }
        Field s = Mutates.class.getDeclaredField("fixed");
        s.setAccessible(true);
        try {
            s.setInt(null, 2);
            System.out.println("set");
        } catch (Exception e) {
            System.out.println(e);
        }
    }
}
