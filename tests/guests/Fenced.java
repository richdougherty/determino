/** One thread fills a box and shows it in a plain field, but takes a lock of its own in between: on ARM too the box is full when the other sees it. */
public class Fenced {
    static class Box { int size; }
    static Box shown;

    static void fill() {
        Box box = new Box();
        box.size = 3;
        synchronized (Fenced.class) { }
        shown = box;
    }

    static void look() {
        Box box = shown;
        System.out.println(box == null ? "no box" : "box " + box.size);
    }

    public static void main(String[] a) throws Exception {
        Thread fills = new Thread(Fenced::fill, "fills"), looks = new Thread(Fenced::look, "looks");
        fills.start();
        looks.start();
    }
}
