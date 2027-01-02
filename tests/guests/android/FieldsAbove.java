import java.lang.reflect.Field;

/** Public fields: those of the superclasses are among them, and those of objects stand before static ones. */
public class FieldsAbove {
    public static class Above {
        public static int a;
        public int z;
        public int b;
        int hidden;
    }

    public static class Below extends Above {
        public static int c;
        public int y;
    }

    public static void main(String[] args) {
        for (Field f : Below.class.getFields()) {
            System.out.println(f.getDeclaringClass().getSimpleName() + "." + f.getName());
        }
    }
}
