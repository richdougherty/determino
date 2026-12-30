/** Calls that can come to one method only, or to several, by which classes are there and what became of them. */
public class OneMethod {
    abstract static class Shape { abstract int corners(); }
    static class Round extends Shape { int corners() { return 0; } }
    static class Square extends Shape { int corners() { return 4; } }

    /** Its method is overridden by a class that can have no objects. */
    static class Plain { int kind() { return 1; } }
    abstract static class Middle extends Plain { static int made; int kind() { return 2; } }

    /** The class below has the method from one that knows nothing of the interface. */
    interface Named { int name(); }
    static class Above { public int name() { return 7; } }
    static class Below extends Above implements Named { }

    static int corners(Shape s) { return s.corners(); }
    static int kind(Plain p) { return p.kind(); }
    static int name(Named n) { return n.name(); }

    static void stage(String name, Shape shape) {
        System.out.println(name + " " + corners(shape) + kind(new Plain()) + name(new Below()));
    }

    public static void main(String[] args) throws Exception {
        Shape round = new Round();
        stage("alone", round);
        Class.forName("OneMethod$Square", false, OneMethod.class.getClassLoader());
        stage("loaded", round);
        Object squares = new Square[1];
        stage("array", round);
        Middle.made++;
        stage("begun", new Square());
    }
}
