/** One thread fills in a value, and after a fence says in a plain field that it is there. On ARM a reader that sees the second can still load the old value. With an argument the reader has a fence between the two. */
public class Stale {
    static int value;
    static boolean known;

    static void find() {
        value = 3;
        java.lang.invoke.VarHandle.storeStoreFence();
        known = true;
    }

    static void look() {
        System.out.println(known ? "value " + value : "not known");
    }

    public static void main(String[] a) throws Exception {
        Thread finds = new Thread(Stale::find, "finds"), looks = new Thread(Stale::look, "looks");
        if (a.length > 0) looks = new Thread(() -> { if (known) { java.lang.invoke.VarHandle.loadLoadFence(); look(); } }, "looks");
        finds.start();
        looks.start();
    }
}
