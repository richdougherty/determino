import java.util.*;
import static java.util.FormatProcessor.FMT;
public class Previewed {
    record P(int x, Object y) {}
    static String of(Object o) { return switch (o) { case P(int x, String _) when x > 1 -> "s" + x; case P(_, P(var a, _)) -> "p" + a; case P _ -> "other"; default -> "none"; }; }
    public static void main(String[] args) throws Exception {
        int a = 3; String n = "you";
        System.out.println(STR."\{a} + 1 = \{a + 1}, \{n.toUpperCase()}");
        System.out.println(FMT."%05d\{a} %s\{n}");
        StringTemplate t = StringTemplate.RAW."x\{a}y\{n}"; System.out.println(t.fragments() + " " + t.values());
        System.out.println(of(new P(2, "a")) + of(new P(1, new P(7, 0))) + of(new P(0, 1)) + of(1));
        int c = 0; for (var _ : List.of(1, 2, 3)) c++; System.out.println(c);
        try { Integer.parseInt("x"); } catch (NumberFormatException _) { System.out.println("caught"); }
    }
}
