import java.util.function.*;
/** Stable values of 25. */
class Stable {
    static final StableValue<String> V = StableValue.of();
    static final Supplier<Integer> S = StableValue.supplier(() -> { IO.println("once"); return 7; });
    void main() throws Exception {
        IO.println(V.trySet("a") + " " + V.trySet("b") + " " + V.orElseThrow());
        Thread[] all = new Thread[3]; for (int i = 0; i < 3; i++) (all[i] = new Thread(() -> S.get())).start(); for (var t : all) t.join();
        IO.println(S.get());
        var l = StableValue.list(3, i -> i * i); IO.println(l.get(2) + " " + l);
        try { V.setOrThrow("c"); } catch (IllegalStateException e) { IO.println(e.getMessage()); }
    }
}
