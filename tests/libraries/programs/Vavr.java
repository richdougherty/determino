import io.vavr.*;
import io.vavr.collection.*;
import io.vavr.control.*;
import static io.vavr.API.*;
import static io.vavr.Predicates.*;

public class Vavr {
    public static void main(String[] a) {
        System.out.println(List.of(3, 1, 2).sorted().prepend(0) + " " + HashMap.of("a", 1).put("b", 2).size() + " " + Stream.from(1).filter(i -> i % 7 == 0).take(3).toList());
        System.out.println(Try.of(() -> 1 / 0).recover(ArithmeticException.class, -1).get() + " " + Option.of(null).isEmpty() + " " + Either.left("l").swap().get());
        Object o = 5;
        System.out.println(Match(o).of(Case($(instanceOf(String.class)), "s"), Case($(instanceOf(Integer.class)), i -> "i" + i), Case($(), "other")));
        System.out.println(io.vavr.concurrent.Future.of(() -> 6 * 7).await().get());
        var big = Vector.range(0, 1000);
        System.out.println(big.update(500, -1).get(500) + " " + big.get(500) + " " + Tuple.of(1, "x").map2(s -> s + "y"));
        System.exit(0);
    }
}
