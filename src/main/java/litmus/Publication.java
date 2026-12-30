package litmus;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.L_Result;

public class Publication {
    static String read(java.util.function.Supplier<Object> value) {
        try {
            return String.valueOf(value.get());
        } catch (NullPointerException e) {
            return "NullPointerException";
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "hello you", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = "hello null", expect = Expect.FORBIDDEN, desc = "The object without its value.")
    @State
    public static class Def {
        WithDef shared;

        @Actor
        public void writer() {
            shared = new WithDef("you");
        }

        @Actor
        public void reader(L_Result r) {
            WithDef x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "hello you", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = "hello null", expect = Expect.ACCEPTABLE_INTERESTING, desc = "The object without its value.")
    @State
    public static class LazyVal {
        WithLazyVal shared;

        @Actor
        public void writer() {
            shared = new WithLazyVal("you");
        }

        @Actor
        public void reader(L_Result r) {
            WithLazyVal x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "hello you!", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = "hello null", expect = Expect.FORBIDDEN, desc = "The object without its value.")
    @State
    public static class ComputedDefField {
        ComputedDef shared;

        @Actor
        public void writer() {
            shared = new ComputedDef("you");
        }

        @Actor
        public void reader(L_Result r) {
            ComputedDef x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "hello you!", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = "hello null", expect = Expect.ACCEPTABLE_INTERESTING, desc = "The object without its value.")
    @State
    public static class ComputedLazyValField {
        ComputedLazyVal shared;

        @Actor
        public void writer() {
            shared = new ComputedLazyVal("you");
        }

        @Actor
        public void reader(L_Result r) {
            ComputedLazyVal x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "hello you", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = "NullPointerException", expect = Expect.ACCEPTABLE_INTERESTING, desc = "The object without its value.")
    @State
    public static class ByNameLazyVal {
        ByName shared;

        @Actor
        public void writer() {
            shared = new ByName(() -> "hello you");
        }

        @Actor
        public void reader(L_Result r) {
            ByName x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "hello you", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = "NullPointerException", expect = Expect.ACCEPTABLE_INTERESTING, desc = "The object without its value.")
    @State
    public static class CatsLater {
        cats.Eval<String> shared;

        @Actor
        public void writer() {
            shared = cats.Eval$.MODULE$.later(() -> "hello you");
        }

        @Actor
        public void reader(L_Result r) {
            cats.Eval<String> x = shared;
            r.r1 = x == null ? "none" : read(() -> x.value());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "abc", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = ".*null.*", expect = Expect.ACCEPTABLE_INTERESTING, desc = "The object without a value.")
    @State
    public static class Three {
        ThreeLazyVal shared;

        @Actor
        public void writer() {
            shared = new ThreeLazyVal("a", "b", "c");
        }

        @Actor
        public void reader(L_Result r) {
            ThreeLazyVal x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "abc", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = ".*null.*", expect = Expect.FORBIDDEN, desc = "The object without a value.")
    @State
    public static class ThreeWithDef {
        ThreeDef shared;

        @Actor
        public void writer() {
            shared = new ThreeDef("a", "b", "c");
        }

        @Actor
        public void reader(L_Result r) {
            ThreeDef x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "iabcdefgh", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = ".*null.*", expect = Expect.ACCEPTABLE_INTERESTING, desc = "The object without a value.")
    @State
    public static class Nine {
        NineLazyVal shared;

        @Actor
        public void writer() {
            shared = new NineLazyVal("a", "b", "c", "d", "e", "f", "g", "h", "i");
        }

        @Actor
        public void reader(L_Result r) {
            NineLazyVal x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "hello you", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = ".*null.*", expect = Expect.FORBIDDEN, desc = "The object without a value.")
    @State
    public static class Fenced {
        FencedLazyVal shared;

        @Actor
        public void writer() {
            shared = new FencedLazyVal("you");
        }

        @Actor
        public void reader(L_Result r) {
            FencedLazyVal x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }

    @JCStressTest
    @Outcome(id = "none", expect = Expect.ACCEPTABLE, desc = "Not there yet.")
    @Outcome(id = "iabcdefgh", expect = Expect.ACCEPTABLE, desc = "The whole object.")
    @Outcome(id = ".*null.*", expect = Expect.FORBIDDEN, desc = "The object without a value.")
    @State
    public static class FencedNine {
        FencedNineLazyVal shared;

        @Actor
        public void writer() {
            shared = new FencedNineLazyVal("a", "b", "c", "d", "e", "f", "g", "h", "i");
        }

        @Actor
        public void reader(L_Result r) {
            FencedNineLazyVal x = shared;
            r.r1 = x == null ? "none" : read(() -> x.text());
        }
    }
}
