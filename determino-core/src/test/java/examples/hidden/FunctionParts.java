package examples.hidden;

class FunctionParts {
    public static final StringBuffer order = new StringBuffer();
    public static int calls = Integer.parseInt("5");

    static {
        order.append("FunctionParts ");
    }

    public static int next() {
        return ++calls;
    }
}
