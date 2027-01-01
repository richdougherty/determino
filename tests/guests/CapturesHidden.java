import java.util.function.Supplier;

/** The type of a lambda's call site has a class that the code there may not name. */
public class CapturesHidden {
    public static void main(String[] args) {
        var hidden = near.Near.hidden();
        System.out.println(hidden);
        try {
            Supplier<String> says = () -> "" + hidden;
            System.out.println(says.get());
        } catch (IllegalAccessError e) {
            System.out.println(e.getMessage());
        }
        try {
            System.out.println("with it: " + hidden);
        } catch (IllegalAccessError e) {
            System.out.println(e.getMessage());
        }
    }
}
