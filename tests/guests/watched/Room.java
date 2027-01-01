package watched;

/** A class further out and one further up have a field of the same name: {@code label} is the one further out, as the other is private. */
public class Room {
    private final String label = "of the room";

    class Chair extends Furniture {
        void use() {
            here();
        }
    }

    static void here() {}

    public static void main(String[] args) {
        Furniture any = new Furniture();
        here();
        new Room().new Chair().use();
        here();
    }
}

class Furniture {
    private final String label = "of the furniture";
    private final int age = 7;
}
