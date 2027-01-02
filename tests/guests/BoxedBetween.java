/** What the other thread stored shows before or after an object is made from it: that is all that tells two of its ends apart. */
public class BoxedBetween extends Shapes.Shape {
    public static void main(String[] args) throws Exception {
        new BoxedBetween().run(new BoxedBetween());
    }

    @Override
    int a() {
        synchronized (this) {
            box = new Shapes.Box(all[0]);
        }
        synchronized (this) {
            return all[0];
        }
    }

    @Override
    int b() {
        synchronized (this) {
            all[0] = 1;
        }
        return 0;
    }

    @Override
    String end() {
        return r + " " + box.in;
    }
}
