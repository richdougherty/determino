import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** The classes of lambdas have a number in their name, and texts are made of bytes with and without a negative one. */
public class Numbered {
    static Supplier<String> of(int i) {
        return () -> "a" + i;
    }

    static String named(Object o) {
        return o.getClass().getName().replaceAll("0x[0-9a-f]+", "0x");
    }

    static void threw() {
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            System.out.println(e.getClassName().replaceAll("0x[0-9a-f]+", "0x") + "." + e.getMethodName());
        }
    }

    public static void main(String[] args) {
        Runnable r = () -> {};
        Runnable made = Numbered::new;
        Function<String, Integer> length = String::length;
        Object[] all = {r, made, length, of(1), of(2)};
        for (Object o : all) System.out.println(named(o) + " " + o.getClass().isHidden());
        System.out.println(List.of(1, 2).stream().map(x -> x + 1).map(Object::toString).toList());
        Runnable last = Numbered::threw;
        System.out.println(named(last));
        last.run();
        for (int size : new int[] {1, 7, 8, 33}) {
            for (int at : new int[] {-1, 0, size - 1}) {
                byte[] b = new byte[size];
                java.util.Arrays.fill(b, (byte) 'x');
                if (at >= 0) b[at] = (byte) 0xe9;
                String s = new String(b, StandardCharsets.UTF_8);
                System.out.println(size + " " + at + " " + s.length() + " " + s.indexOf('\ufffd') + " " + s.hashCode());
            }
        }
    }
}
