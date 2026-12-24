package examples.hidden;

/** Public fields and methods whose types include the package-private {@link Shape}. */
public final class Shapes {
    public static final Shape SQUARE = () -> "square";
    public static Shape current = SQUARE;

    private Shapes() {}

    public static String describe(Shape s) {
        return s.name();
    }
}
