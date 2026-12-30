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
}
