/** One thread stores data and then a flag, the other reads the flag and then the data: with a plain flag, a volatile
 * one, and an object that is reached through a plain field, its own fields plain and final. */
public class Flags {
    static class Box {
        int plain;
        Box(int v) {
            plain = v;
        }
    }

    static class Final {
        final int kept;
        Final(int v) {
            kept = v;
        }
    }

    static int data, flag;
    static int data2;
    static volatile int volatileFlag;
    static Box box;
    static Final fin;

    static String seen = "", seen2 = "", seen3 = "", seen4 = "";

    public static void main(String[] args) throws Exception {
        new Box(0);
        new Final(0);
        Thread writer = new Thread(() -> {
            data = 1;
            flag = 1;
            data2 = 1;
            volatileFlag = 1;
            box = new Box(1);
            fin = new Final(1);
        });
        Thread reader = new Thread(() -> {
            seen = flag + "" + data;
            seen2 = volatileFlag + "" + data2;
            Box b = box;
            seen3 = b == null ? "null" : "" + b.plain;
            Final f = fin;
            seen4 = f == null ? "null" : "" + f.kept;
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        System.out.println(seen + " " + seen2 + " " + seen3 + " " + seen4);
    }
}
