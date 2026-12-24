package examples.hidden;

/** Package-private, and a class: a value read from a field of this type needs a cast that other packages can't make. */
class Part {
    @Override
    public String toString() {
        return "part";
    }
}
