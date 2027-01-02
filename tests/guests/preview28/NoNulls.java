import jdk.internal.vm.annotation.NullRestricted;

/** A field that the JDK's own annotation says can't hold null. On a real JDK 28 the store throws. */
public class NoNulls {
    static value class Point {
        int x;

        Point(int x) {
            this.x = x;
        }
    }

    static class Holder {
        @NullRestricted Point point;

        Holder(Point p) {
            point = p;
            super();
        }
    }

    public static void main(String[] args) {
        System.out.println("before");
        try {
            new Holder(null);
            System.out.println("stored");
        } catch (NullPointerException e) {
            System.out.println(e.getMessage());
        }
    }
}
