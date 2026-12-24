package examples.nodes;

/** A node class with two methods {@code serve} of one parameter each: which one a node runs can't be told. */
public final class Overloads {
    public static void serve(String mode) {}

    public static void serve(Integer mode) {}
}
