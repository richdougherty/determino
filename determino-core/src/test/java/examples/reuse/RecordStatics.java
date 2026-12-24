package examples.reuse;

/** A record with a static that each run changes: set back by the record's own reset, like any class's. */
public class RecordStatics {
    record Point(int x) {
        static int made;

        Point {
            made++;
        }
    }

    public static void main(String[] args) {
        new Point(1);
        new Point(2);
        System.out.println(Point.made);
    }
}
